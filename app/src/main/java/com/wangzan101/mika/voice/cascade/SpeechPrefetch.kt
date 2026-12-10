package com.wangzan101.mika.voice.cascade

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 电话拨号的那一刻就开始合成开场、来意和垫话(一句 TTS 要 3–4 秒,响铃只有几秒),
 * 接通后交给 [CascadeVoiceSession.adoptPrefetched],同一句不再合成。
 * 切句和朗读前的改写与通话里一致([CascadeVoiceSession.prefetchSpeech]),所以缓存的键对得上。
 */
class SpeechPrefetch internal constructor(
    private val speak: suspend (String) -> CascadeVoiceSession.PcmAudioOut,
    private val ttsText: (String) -> String,
    scope: CoroutineScope,
) {
    /** 一句合成失败不连累通话:挂在调用方的 Job 下面,但用 SupervisorJob 隔开。 */
    private val scope = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.IO)
    internal val cache = ConcurrentHashMap<String, Deferred<CascadeVoiceSession.PcmAudioOut>>()

    fun prefetch(text: String) {
        if (text.isBlank()) return
        CascadeVoiceSession.pieces(text).forEach { piece ->
            cache.computeIfAbsent(piece) { scope.async { speak(ttsText(piece)) } }
        }
    }

    /** 先合成 [first](开场、来意),它们好了再合成 [rest](垫话、通用句),免得一起抢朗读服务拖慢开场。 */
    fun prefetchInOrder(first: List<String>, rest: List<String>) {
        first.forEach(::prefetch)
        scope.launch {
            first.flatMap(CascadeVoiceSession::pieces).forEach { piece -> runCatching { cache[piece]?.await() } }
            rest.forEach(::prefetch)
        }
    }
}
