package com.wangzan101.mika.voice.cascade

import com.wangzan101.mika.calls.CallFarewellPolicy
import com.wangzan101.mika.calls.CallRealtimeSession
import com.wangzan101.mika.calls.VolcRealtimeEvent
import com.wangzan101.mika.calls.VolcRealtimeException
import com.wangzan101.mika.calls.persona.CallPlan
import com.wangzan101.mika.calls.persona.CallPlanner
import com.wangzan101.mika.calls.persona.PhoneScript
import com.wangzan101.mika.calls.persona.TurnDecision
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.ReplyContext
import com.wangzan101.mika.core.model.usage.ConversationMeter
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.model.VoiceErrorCategory
import com.wangzan101.mika.voice.model.VoiceModelError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

/** What one utterance turned into. */
private sealed interface Heard {
    data class Text(val text: String) : Heard
    data class Failed(val error: Throwable?) : Heard
}

/**
 * A standard (listen → think → speak) call behind the same seam as a realtime voice model, so the phone bridge and
 * the in-app voice call drive it unchanged.
 *
 * - Listen: incoming 16 kHz PCM is cut into utterances by loudness ([UtteranceDetector]); each utterance is fed to
 *   its own speech-to-text session through a [FeedRecorder] and closed after [silenceMs] of quiet.
 * - Think: finished utterances, in order, go to the [brain]. Utterances that finish while the user is already talking
 *   again are held and joined with the next one, so one thought gets one reply.
 * - Speak: reply text is cut at sentence marks and commas, each piece is synthesized and sent as 24 kHz PCM, paced
 *   so at most [aheadMs] of audio is queued ahead of real time.
 *
 * When the other side talks over the assistant ([bargeIn]) the reply stops; without barge-in, input is ignored while
 * the assistant is audible.
 */
class CascadeVoiceSession internal constructor(
    private val brain: DeskBrain,
    private val listen: (FeedRecorder) -> SpeechSession,
    private val speak: suspend (String) -> PcmAudioOut,
    silenceMs: Int,
    private val bargeIn: Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    private val aheadMs: Long = 5_000,
    private val chunkMs: Int = 100,
    private val maxFailures: Int = 3,
    meter: ConversationMeter? = null,
    /** Phone calls: the bridge plays behind [audibleUntil] and the line echoes it back; keep ignoring input this long after. */
    private val echoTailMs: Long = 0L,
    maxUtteranceMs: Int = 30_000,
    minStartLevel: Float? = null,
    /** 电话断句用的相对门限和底噪下限,见 [UtteranceDetector];0 / null 为作者原样。 */
    relativeKeep: Float = 0f,
    minFloor: Float? = null,
    /** 回声尾巴过后再多这么久只认更响、更长的声音(防回声误判成对方开口),不再完全不听。 */
    private val strictTailMs: Long = 0L,
    /**
     * 边合成边出声的朗读(电话用)。没预合成的句子走它,第一块声音一到就开始播,
     * 不等整句合成完;它出错且还没出声时退回 [speak]。null 为原样(整句合成)。
     */
    private val speakStream: ((String) -> Flow<PcmAudioOut>)? = null,
) : CallRealtimeSession {
    /** Synthesized speech: 16-bit mono PCM at [sampleRate]. */
    class PcmAudioOut(val pcm: ByteArray, val sampleRate: Int)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher + (meter ?: EmptyCoroutineContext))
    private val out = Channel<VolcRealtimeEvent>(Channel.UNLIMITED)
    override val events: Flow<VolcRealtimeEvent> = out.receiveAsFlow()
    override val inputSampleRate: Int get() = INPUT_RATE
    override val outputSampleRate: Int get() = OUTPUT_RATE
    override val inputChunkBytes: Int get() = INPUT_RATE / 50 * 2

    private val lock = Any()
    private val detector = if (minStartLevel != null)
        UtteranceDetector(silenceMs, INPUT_RATE, maxUtteranceMs = maxUtteranceMs, minStart = minStartLevel, minKeep = minStartLevel * 0.7f,
            relativeKeep = relativeKeep, minFloor = minFloor ?: UtteranceDetector.DEFAULT_MIN_FLOOR)
    else UtteranceDetector(silenceMs, INPUT_RATE, maxUtteranceMs = maxUtteranceMs)
    private var levelLogAt = 0L
    private var levelMax = 0f
    private val prefetched = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<PcmAudioOut>>()

    /**
     * Starts synthesizing [text] now so the opening line is ready the moment the audio bridge opens.
     * 预合成的音频整通电话都留着(同一句再说不用再合成);合成失败的那句下次重来。
     */
    fun prefetchSpeech(text: String) {
        if (closed || text.isBlank()) return
        pieces(text).forEach { piece ->
            val old = prefetched[piece]
            if (old == null || (old.isCompleted && old.getCompletionExceptionOrNull() != null)) {
                prefetched[piece] = scope.async { speak(ttsText(piece)) }
            }
        }
    }

    /** 拨号时已经开始合成的句子([SpeechPrefetch]),接通后并进来;这里已有的不覆盖。 */
    fun adoptPrefetched(prefetch: SpeechPrefetch) {
        prefetch.cache.forEach { (piece, audio) -> prefetched.putIfAbsent(piece, audio) }
    }

    /** [text] 的每一段都已合成好(等它们合成完);有一段没有或失败为 false。 */
    private suspend fun prefetchedReady(text: String): Boolean = pieces(text).all { piece ->
        val d = prefetched[piece] ?: return@all false
        runCatching { d.await() }.isSuccess
    }

    // ---- 人设与预合成计划器 ----
    /** 本通电话按人设说话:朗读前口语化([PhoneScript.speakable])、显示去掉语气标签、自称秘书。 */
    @Volatile private var persona = false
    /** 外拨有任务时的计划器:对方说完一句先让它(Jev)选预合成的话,选不中再交给 [brain] 现想。 */
    @Volatile private var planner: CallPlanner? = null
    @Volatile private var lastHeard = ""
    private var nextBranches: Job? = null
    /** 对方长时间不出声时先问再挂,只在人设电话里开。guarded by lock */
    private val silence = CallerSilencePolicy()
    private var silenceWatch: Job? = null

    /**
     * 接上人设和计划器。计划器一建好就有代码拼的开场、来意、垫话和通用句([CallPlanner.quick]),这里先确保都在合成;
     * 模型写的完整计划([plan])好了以后再把新分支、常驻问答预合成,模型写的来意合成好了、对方还没听到来意时换上它。
     * 在开场白之前调。
     */
    fun attachPersona(planner: CallPlanner?, plan: Deferred<CallPlan?>?, persona: Boolean) {
        this.persona = persona || planner != null
        this.planner = planner
        if (this.persona) synchronized(lock) {
            if (silenceWatch == null) silenceWatch = scope.launch { watchSilence() }
        }
        planner?.quick?.texts()?.forEach(::prefetchSpeech)
        if (planner != null) { prefetchSpeech(MISSED_ASK); prefetchSpeech(ALT_FILLER) }
        if (plan != null) scope.launch {
            val p = runCatching { plan.await() }.getOrNull() ?: return@launch
            // 模型写的来意先合成(排在分支、问答前面),好让它赶在对方应声前换上
            val better = p.altPurpose
            val adopt = planner != null && better.isNotBlank() && better != p.purpose
            if (adopt) prefetchSpeech(better)
            p.texts().forEach(::prefetchSpeech)
            devLog(tag = "MikaPersona", msg = "prefetched ${p.texts().size} planned lines")
            if (adopt && prefetchedReady(better)) planner?.adoptPurpose(better)
        }
    }

    /** 送去朗读的文字:人设通话按嘴上说的写法改(号码分组、6:30→六点半);语气标签保留。 */
    private fun ttsText(piece: String): String = if (persona) PhoneScript.speakable(piece) else piece

    /** 显示用:去掉 Fish 语气标签。 */
    private fun shown(piece: String): String = if (persona) PhoneScript.untag(piece).trim() else piece

    /**
     * 对方说完一句:模型现想和计划器(Jev 选句)同时开始。计划器选中预合成的句子就停掉模型、直接播;
     * 判成不用回(应声、无关的话)也停掉模型;判成现想就接着用已经在写的那句,省掉 Jev 那一秒。
     * 模型的话在计划器判完之前一个字都不出声,工具调用也等判完。
     */
    private suspend fun planned(p: CallPlanner, text: String, ctx: ReplyContext) {
        p.heard(text)
        val t0 = clock()
        val gate = kotlinx.coroutines.sync.Mutex()
        val buf = StringBuilder()
        val pending = StringBuilder()
        var open = false
        var checked = false
        var ignored = false
        var firstAt = 0L
        val first = CompletableDeferred<Unit>()
        val useLive = CompletableDeferred<Boolean>()
        var usedFiller = ""
        // 已经说出去的(垫话之后的模型原话)
        suspend fun flushIfReady() {
            if (!checked) {
                val t = pending.toString().trim()
                val decided = t.length >= IGNORE_MARK.length || (!IGNORE_MARK.startsWith(t) && !"忽略".startsWith(t))
                if (!decided) return
                checked = true
                if (firstAt == 0L) firstAt = clock()
                if (isIgnore(t)) ignored = true
                first.complete(Unit)
            }
            if (open && !ignored && pending.isNotEmpty()) {
                val out = pending.toString()
                pending.clear()
                ctx.say(out)
            }
        }
        coroutineScope {
            val llm = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                // reply 一进来就把对方这句记进模型的历史(和 brain.heard 一样),之后才挂起去请求
                brain.reply(text, object : ReplyContext {
                    override suspend fun say(delta: String) {
                        gate.lock()
                        try {
                            if (ignored) return
                            buf.append(delta)
                            pending.append(delta)
                            flushIfReady()
                        } finally { gate.unlock() }
                    }
                    override suspend fun callTool(name: String, arguments: JsonObject): JsonObject? {
                        if (!useLive.await()) throw CancellationException("speculative reply dropped")
                        return ctx.callTool(name, arguments)
                    }
                })
            }
            llm.invokeOnCompletion { first.complete(Unit) }
            val decision = try {
                p.turn(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                devLog(tag = "MikaPersona", msg = "planner turn failed: ${e.message}")
                TurnDecision.Live(p.fillerFor(text), "low", "planner failed")
            }
            devLog(tag = "MikaPersona", msg = "turn: ${decision::class.simpleName} ${(decision as? TurnDecision.Say)?.id.orEmpty()} +${clock() - t0}ms")
            val askAgain = synchronized(lock) {
                val ask = missedStart && !missedAsked && decision is TurnDecision.Quiet
                missedStart = false
                if (decision !is TurnDecision.Quiet) calleeSpoke = true
                ask
            }
            if (askAgain || decision !is TurnDecision.Live) {
                useLive.complete(false)
                llm.cancel()
                llm.join()
            }
            if (askAgain) {
                synchronized(lock) { missedAsked = true }
                devLog(tag = "MikaPersona", msg = "missed start; only heard \"${text.take(10)}\", asking again")
                ctx.say(MISSED_ASK)
                brain.remember(MISSED_ASK)
                p.said(MISSED_ASK)
                return@coroutineScope
            }
            when (decision) {
                // 对方这句已经由 reply 记进历史
                is TurnDecision.Quiet -> Unit
                is TurnDecision.Say -> {
                    val ack = decision.ack?.takeIf { it.isNotBlank() }
                    if (ack != null) ctx.say(ack + "\n")
                    // 计划里标了收尾的话,本身不像道别就补一句「再见」,播完由道别检测挂断
                    val line = if (decision.end && !CallFarewellPolicy.isAssistantClosing(decision.say))
                        decision.say.trimEnd() + (if (decision.say.trimEnd().lastOrNull()?.let { it in "。！!." } == true) "" else "。") + "再见。"
                    else decision.say
                    ctx.say(line)
                    val said = listOfNotNull(ack, line).joinToString("")
                    brain.remember(said)
                    p.said(said)
                    if (decision.end) devLog(tag = "MikaPersona", msg = "planned line ends the call: ${decision.id}")
                }
                is TurnDecision.Live -> {
                    useLive.complete(true)
                    // 模型已经写了一会儿:[FILLER_GATE_MS] 内出第一句就直接说;不然垫一句。
                    // 专注开着时只在对方像是在问我们时才垫话(无关的碎句垫了话就收不回来了)。
                    val quick = kotlinx.coroutines.withTimeoutOrNull(FILLER_GATE_MS) { first.await() } != null
                    gate.lock()
                    try {
                        if (!ignored) {
                            val fillOk = !p.focus || PhoneScript.QUESTION_LIVE.containsMatchIn(text)
                            if (!quick && decision.filler.isNotBlank() && fillOk) {
                                usedFiller = pickFiller(decision.filler)
                                ctx.say(usedFiller + "\n")
                            }
                            open = true
                            flushIfReady()
                        }
                    } finally { gate.unlock() }
                    llm.join()
                    gate.lock()
                    try {
                        // 模型很短的整句(没到能判断的长度)写完了:照常说
                        if (!checked && !ignored) {
                            val t = pending.toString().trim()
                            if (isIgnore(t)) ignored = true else { checked = true; flushIfReady() }
                        }
                    } finally { gate.unlock() }
                    val firstMs = if (firstAt > 0L) firstAt - t0 else -1L
                    if (ignored) {
                        devLog(tag = "MikaPersona", msg = "live reply ignored (focus) filler=\"$usedFiller\" heard=\"${text.take(30)}\" llm first +${firstMs}ms")
                        if (usedFiller.isNotBlank()) p.said(usedFiller)
                    } else {
                        devLog(tag = "MikaPersona", msg = "live reply filler=\"$usedFiller\" llm first +${firstMs}ms text=\"${buf.toString().take(40)}\"")
                        p.said(listOf(usedFiller, buf.toString()).filter { it.isNotBlank() }.joinToString(""))
                    }
                }
            }
        }
        // 后台预测下一轮对方会说什么,新分支先合成好
        synchronized(lock) {
            nextBranches?.cancel()
            nextBranches = scope.launch {
                runCatching { p.next() }.getOrNull()?.forEach { prefetchSpeech(it.say) }
            }
        }
    }
    @Volatile private var closed = false
    @Volatile private var lastFiller = ""
    /** 上一句垫话是这句就换成 [ALT_FILLER],两句轮着用。 */
    private fun pickFiller(want: String): String {
        val f = if (want == lastFiller) (if (want == ALT_FILLER) want else ALT_FILLER) else want
        lastFiller = f
        return f
    }
    @Volatile private var muted = false

    // Listening state, guarded by [lock].
    private var recorder: FeedRecorder? = null
    private var speech: SpeechSession? = null
    private var turnSerial = 0
    private val turns = Channel<Pair<Int, CompletableDeferred<Heard>>>(Channel.UNLIMITED)
    private var held = "" // guarded by lock
    /**
     * 正在回的这句对方的话。回复还没完整想好(Jev 选句中、垫话后模型还在现想)就被对方新开口打断时,
     * 这句话不算回过,并回 [held] 和下一句合起来再想,不会因为对方补一个「嗯」就把问题丢了。guarded by lock
     */
    private var inFlight: InFlight? = null
    private class InFlight(val text: String) { @Volatile var answered = false }
    /** 接通头上录音全零、醒来前对方说的话没听到;醒来后第一句只是应声或一直不出声时,补问一次。guarded by lock */
    private var missedStart = false
    private var missedAsked = false
    /** 对方已经说过一句不只是应声的话(计划器没判成 Quiet)。guarded by lock */
    private var calleeSpoke = false
    /** 开了头、还没想完的用户话数:有这样的话在,说明用户在说或刚说完还没回。 */
    private var unheard = 0

    // Speaking state.
    @Volatile private var reply: Job? = null
    /**
     * 开场白(和道别)这段回复:对方一接起来常先说一句「喂」,开场白还没出声时不被它打断;
     * Mika 想好的回复也不打断它,排在它后面说:声音已经全部送出、还没播完时也一样。
     * 只有开场白已经在播、对方插话时才停。guarded by lock
     */
    private var greeting: Job? = null
    // Keep cancelled replies until they finish, even if a replacement is itself interrupted while waiting.
    private val replyJobs = mutableSetOf<Job>() // guarded by lock
    // 等着说的后台消息及各自的收尾回调:手上的回复说完、用户也没在说时才轮到;排着的用户插话也不丢。guarded by lock
    private val notices = ArrayDeque<Pair<String, (Boolean) -> Unit>>()
    @Volatile private var audibleUntil = 0L
    private val failures = AtomicInteger(0)
    private val callIds = AtomicInteger(0)
    /** Call ids stay unique across reconnects (the in-app call never accepts a replayed id). */
    private val sessionTag = java.util.UUID.randomUUID().toString().take(8)
    private val pendingTools = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val orphanedTools = ConcurrentHashMap<String, String>()

    init {
        scope.launch { thinkLoop() }
    }

    override fun sendPcm16(bytes: ByteArray, byteCount: Int): Boolean {
        if (closed) return false
        val samples = Pcm16.toSamples(bytes, byteCount)
        synchronized(lock) {
            if (muted) return true
            val audible = isAudible()
            val now = clock()
            levelMax = maxOf(levelMax, Pcm16.level(samples))
            if (now - levelLogAt >= 1_000L) {
                devLog("in level max=${levelMax} floor=${detector.floor} audible=$audible inSpeech=${detector.inSpeech}")
                levelLogAt = now
                levelMax = 0f
            }
            if (audible && !bargeIn) {
                if (detector.inSpeech) endUtterance(cancel = true)
                return true
            }
            // 回声尾巴过后的一小段:还可能有迟到的回声,只认更响、更长的声音(barge-in 的门限)
            val strict = audible || (strictTailMs > 0L && audibleUntil > 0L && audibleUntil + echoTailMs + strictTailMs > now)
            var at = 0
            while (at < samples.size) {
                val end = minOf(samples.size, at + FRAME)
                val frame = samples.copyOfRange(at, end)
                at = end
                when (detector.push(frame, strict = strict)) {
                    UtteranceDetector.Signal.Start -> startUtterance(detector.takePreroll())
                    UtteranceDetector.Signal.Speech -> recorder?.feed(frame)
                    UtteranceDetector.Signal.End -> endUtterance(cancel = false)
                    UtteranceDetector.Signal.None -> Unit
                }
            }
        }
        return true
    }

    override fun sendGreeting(text: String): Boolean {
        if (closed || text.isBlank()) return false
        synchronized(lock) {
            planner?.said(text)
            startReply {
                brain.remember(text)
                it.say(text)
            }
            greeting = reply
            val opening = reply
            val p = planner
            if (p != null && opening != null) scope.launch { purposeIfNoAnswer(p, opening, clock()) }
        }
        return true
    }

    /**
     * 开场白播完后 [OPENING_GAP_MS] 内对方没开口,就像真人一样接着说来意,不干等。
     * 华为卡 2 VoLTE 接通头二十来秒常常收不到对方声音(对方其实应了),这样对方的下一句落在能听到的时候。
     */
    private suspend fun purposeIfNoAnswer(p: CallPlanner, opening: Job, openingAt: Long) {
        opening.join()
        while (!closed && isAudible()) delay(chunkMs.toLong())
        delay(OPENING_GAP_MS)
        synchronized(lock) {
            if (closed || utteranceAt >= openingAt || unheard > 0 || detector.inSpeech || reply?.isActive == true) return
            val purpose = p.purposeUnprompted() ?: return
            devLog(tag = "MikaPersona", msg = "no answer ${OPENING_GAP_MS}ms after opening; saying purpose")
            p.said(purpose)
            startReply {
                brain.remember(purpose)
                it.say(purpose)
            }
        }
    }

    /**
     * 通话录音头上一直是零(华为卡 2 VoLTE 头二十来秒),重建后第一次收到对方声音时调,[deafMs] 是聋了多久。
     * 这段里对方很可能已经回了话(12-06 实测:对方答了,Mika 一句没听到就干等)。之后第一句只是「嗯」之类,
     * 或 [MISSED_WAIT_MS] 内对方没说成一句,就像真人信号不好时一样补问一次;只问一次,只在人设电话里。
     */
    fun captureWoke(deafMs: Long) {
        val p = planner ?: return
        synchronized(lock) {
            if (closed || missedAsked || calleeSpoke || deafMs < MISSED_MIN_DEAF_MS) return
            missedStart = true
        }
        devLog(tag = "MikaPersona", msg = "capture woke after ${deafMs}ms deaf")
        scope.launch {
            delay(MISSED_WAIT_MS)
            while (!closed && isAudible()) delay(chunkMs.toLong())
            synchronized(lock) {
                if (closed || missedAsked || !missedStart || calleeSpoke || unheard > 0 || detector.inSpeech ||
                    reply?.isActive == true) return@launch
                missedAsked = true
                missedStart = false
                devLog(tag = "MikaPersona", msg = "missed start; nothing heard ${MISSED_WAIT_MS}ms after waking, asking again")
                p.said(MISSED_ASK)
                startReply {
                    brain.remember(MISSED_ASK)
                    it.say(MISSED_ASK)
                }
            }
        }
    }

    override fun setMuted(muted: Boolean): Boolean {
        if (closed) return false
        synchronized(lock) {
            this.muted = muted
            if (muted && detector.inSpeech) endUtterance(cancel = true)
            if (muted) detector.reset()
        }
        return true
    }

    override fun sendToolResult(callId: String, result: JsonObject): Boolean {
        if (closed) return false
        pendingTools.remove(callId)?.let { return it.complete(result) }
        val name = orphanedTools.remove(callId) ?: return false
        // The reply that asked has been talked over; answer the result as a turn of its own.
        startReply { brain.lateResult(name, result, it) }
        return true
    }

    override fun sendNotice(text: String, ended: (spoken: Boolean) -> Unit): Boolean {
        if (closed || text.isBlank()) return false
        synchronized(lock) {
            notices.addLast(text to ended)
            nextNotice()
        }
        return true
    }

    /** 标准通话的汇报本来就是记进模型历史、由模型自己回的一轮(见 [DeskBrain.notice]),不是照念:提示走同一条路。 */
    override fun sendCue(text: String, ended: (spoken: Boolean) -> Unit): Boolean = sendNotice(text, ended)

    override fun sendUserText(text: String): Boolean {
        if (closed || text.isBlank()) return false
        startReply { brain.reply(text, it) }
        return true
    }

    override fun close() {
        if (closed) return
        closed = true
        val unspoken = synchronized(lock) {
            speech?.cancel()
            recorder?.cancel()
            speech = null
            recorder = null
            notices.toList().also { notices.clear() }
        }
        scope.cancel()
        // 没轮到说的消息也要有交代:算没说出去,调用方改走别的路
        unspoken.forEach { (_, ended) -> ended(false) }
        pendingTools.values.forEach { it.cancel() }
        out.trySend(VolcRealtimeEvent.Closed)
        out.close()
    }

    /** 对方长时间不出声:先问一句,还不出声就道别,道别播完由 [CallPcmBridge] 挂断。 */
    private suspend fun watchSilence() {
        while (!closed) {
            delay(SILENCE_TICK_MS)
            val now = clock()
            val action = synchronized(lock) {
                val busy = reply?.isActive == true || isAudible() || detector.inSpeech || unheard > 0 || notices.isNotEmpty()
                if (busy) { silence.busy(now); CallerSilencePolicy.Action.NONE } else silence.tick(now)
            }
            when (action) {
                CallerSilencePolicy.Action.NONE -> Unit
                CallerSilencePolicy.Action.PROMPT -> {
                    devLog(tag = "MikaPersona", msg = "caller silent; asking if they can hear")
                    sayScripted(CallerSilencePolicy.PROMPT_LINE)
                }
                CallerSilencePolicy.Action.CLOSE -> {
                    devLog(tag = "MikaPersona", msg = "caller still silent; saying goodbye and hanging up")
                    emit(VolcRealtimeEvent.CallerSilent)
                    sayScripted(CallerSilencePolicy.CLOSE_LINE)
                    return
                }
            }
        }
    }

    private fun sayScripted(text: String) {
        prefetchSpeech(text)
        planner?.said(text)
        startReply {
            brain.remember(text)
            it.say(text)
        }
    }

    // ---- listen ----

    private var utteranceAt = 0L
    private fun startUtterance(preroll: ShortArray) {
        utteranceAt = clock()
        devLog("utterance start floor=${detector.floor}")
        val pending = inFlight
        val replying = reply
        interrupt(byUser = true)
        inFlight = null
        // 电话人设(有计划器)时:上一句还没答就被对方接着说打断,把那句并进下一轮;应用内语音保持原样
        if (planner != null && pending != null && !pending.answered && replying != null && replying.isCancelled) {
            held = listOf(pending.text, held).filter { it.isNotBlank() }.joinToString(" ")
            devLog(tag = "MikaPersona", msg = "reply cut before it was ready; carrying: ${pending.text.take(30)}")
        }
        emit(VolcRealtimeEvent.UserSpeaking)
        val feed = FeedRecorder()
        val heard = CompletableDeferred<Heard>()
        val session = try {
            listen(feed)
        } catch (e: Exception) {
            heard.complete(Heard.Failed(e))
            null
        }
        recorder = feed
        speech = session
        feed.feed(preroll)
        unheard++
        turns.trySend(++turnSerial to heard)
        if (session != null) scope.launch {
            try {
                session.events.collect { event ->
                    when (event) {
                        is SpeechEvent.Final -> heard.complete(Heard.Text(event.text.trim()))
                        is SpeechEvent.Failed -> heard.complete(Heard.Failed(failureOf(event.why)))
                        else -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                heard.complete(Heard.Failed(e))
            }
            heard.complete(Heard.Text(""))
        }
    }

    private fun failureOf(why: SpeechFailure): Throwable? = when (why) {
        is SpeechFailure.Provider -> why.error
        is SpeechFailure.Unavailable -> VoiceModelError.IncompleteConfig("Speech recognition cannot listen to a call")
        else -> null
    }

    private fun endUtterance(cancel: Boolean) {
        val session = speech
        speech = null
        recorder = null
        if (cancel) {
            detector.reset()
            session?.cancel()
        } else {
            devLog("utterance end after ${clock() - utteranceAt}ms floor=${detector.floor}")
            session?.release()
            emit(VolcRealtimeEvent.UserSpeechEnded)
        }
    }

    // ---- think ----

    private suspend fun thinkLoop() {
        for ((serial, heard) in turns) {
            val result = heard.await()
            val current = synchronized(lock) { serial == turnSerial && !detector.inSpeech }
            val stop = try {
                think(result, current)
            } finally {
                // 这句想完了(回复已经起头,或没听清):用户这会儿不在说话的话,轮到排着的消息
                synchronized(lock) {
                    unheard--
                    nextNotice()
                }
            }
            if (stop) return
        }
    }

    /** Answers one finished utterance; true when a failure ends the call. */
    private fun think(result: Heard, current: Boolean): Boolean {
        when (result) {
            is Heard.Failed -> {
                emit(VolcRealtimeEvent.UserTranscriptionFailed)
                return fatal(result.error)
            }
            is Heard.Text -> {
                devLog("heard ${clock() - utteranceAt}ms after start, current=$current, text=${result.text.take(40)}")
                failures.set(0)
                // 只有标点的识别结果(「。」)不算一句话
                val own = result.text.takeIf { t -> t.any { it.isLetterOrDigit() } }.orEmpty()
                val text = synchronized(lock) { listOf(held, own).filter { it.isNotBlank() }.joinToString(" ") }
                when {
                    text.isBlank() -> emit(VolcRealtimeEvent.UserTranscriptionEmpty)
                    !current -> synchronized(lock) { held = text }
                    else -> {
                        val turn = InFlight(text)
                        synchronized(lock) { held = ""; inFlight = turn }
                        emit(VolcRealtimeEvent.UserTranscript(text, isFinal = true, isCompleteFinal = true, isCurrentTurn = true))
                        lastHeard = text
                        synchronized(lock) { silence.calleeSpoke(clock(), CallerSilencePolicy.HOLD.containsMatchIn(text)) }
                        val p = planner
                        if (p != null) startReply { planned(p, text, it); turn.answered = true }
                        else startReply { brain.reply(text, it); turn.answered = true }
                    }
                }
                return false
            }
        }
    }

    /** Records one failure; true (and the call is failed) when it cannot recover. */
    private fun fatal(error: Throwable?): Boolean {
        val category = error?.let { VoiceModelError.from(it).category }
        val kind = when {
            category == VoiceErrorCategory.AUTH_FAILED || category == VoiceErrorCategory.MISSING_CREDENTIALS ||
                category == VoiceErrorCategory.INCOMPLETE_CONFIG || category == VoiceErrorCategory.UNSUPPORTED ->
                VolcRealtimeException.Kind.AUTH
            failures.incrementAndGet() >= maxFailures -> when (category) {
                VoiceErrorCategory.RATE_LIMITED -> VolcRealtimeException.Kind.RATE_LIMITED
                VoiceErrorCategory.TIMEOUT -> VolcRealtimeException.Kind.TIMEOUT
                else -> VolcRealtimeException.Kind.NETWORK
            }
            else -> return false
        }
        emit(VolcRealtimeEvent.Failed(VolcRealtimeException(kind)))
        return true
    }

    // ---- speak ----

    private fun isAudible(): Boolean = audibleUntil > 0L && audibleUntil + echoTailMs > clock()

    /**
     * Stops the current reply; the bridge is told so it drops audio already queued.
     * 开场白例外(见 [greeting]):[byUser] 为对方开口,开场白已经在播才停;Mika 自己的新回复不停开场白,
     * 开场白没播完之前都不停。Called under [lock].
     */
    private fun interrupt(byUser: Boolean) {
        val opening = greeting?.takeIf { it.isActive }
        if (opening != null && (!byUser || !isAudible())) {
            // 留着开场白,只撤掉排在它后面、还没出声的回复
            reply?.takeIf { it !== opening }?.cancel()
            reply = opening
            return
        }
        // 开场白这段回复已经结束,送出去的声音还没播完:新回复接在后面说,不清掉还没播的开场白
        if (!byUser && reply != null && reply === greeting && isAudible()) return
        greeting = null
        // 开场白后面排着回复时 reply 指向那条回复,开场白得一起停
        opening?.cancel()
        val job = reply ?: return
        reply = null
        job.cancel()
        if (isAudible()) emit(VolcRealtimeEvent.AssistantInterrupted)
        audibleUntil = 0
    }

    /**
     * 没在回复、用户也没在说(没有说到一半或刚说完还没回的话)时说下一条后台消息;
     * 不然就等(回复结束、用户这句想完时会再来叫)。Called under [lock].
     */
    private fun nextNotice() {
        if (closed || reply?.isActive == true || detector.inSpeech || unheard > 0) return
        val (text, ended) = notices.removeFirstOrNull() ?: return
        startReply(interruptCurrent = false, ended = ended) { brain.notice(text, it) }
    }

    /** [ended] 在这段回复收尾时回一次:完整说完为 true,被打断、出错或通话断了为 false。 */
    private fun startReply(
        interruptCurrent: Boolean = true,
        ended: ((Boolean) -> Unit)? = null,
        block: suspend (ReplyContext) -> Unit,
    ) {
        synchronized(lock) {
            // The new reply waits for the old one to unwind (it closes its tool calls in the brain's history).
            if (interruptCurrent) interrupt(byUser = false)
            val previous = replyJobs.toList()
            var spoken = false
            val next = scope.launch {
                previous.forEach { it.join() }
                try {
                    speakReply(block)
                    // 要交代说没说完的,等已经排出去的声音真的播完;这段里被插话打断照样算没说完
                    if (ended != null) while (isAudible()) delay(chunkMs.toLong())
                    spoken = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fatal(e)
                }
            }
            replyJobs += next
            next.invokeOnCompletion { cause ->
                synchronized(lock) {
                    replyJobs.remove(next)
                    nextNotice()
                }
                ended?.invoke(spoken && cause == null)
            }
            reply = next
        }
    }

    private suspend fun speakReply(block: suspend (ReplyContext) -> Unit) = coroutineScope {
        val pieces = Channel<String>(Channel.UNLIMITED)
        val splitter = SentenceSplitter()
        val player = launch { play(pieces) }
        val replyT0 = clock()
        var firstText = true
        // 这段回复里第一句没预合成的留给 play() 边合成边播,后面的句子一到就在后台整句合成,轮到时已经好了
        var streamClaimed = false
        suspend fun enqueue(raw: String) {
            val piece = if (persona) PhoneScript.secretary(raw, lastHeard) else raw
            if (speakStream != null && !prefetched.containsKey(piece)) {
                if (streamClaimed) prefetchSpeech(piece) else streamClaimed = true
            }
            pieces.send(piece)
        }
        val ctx = object : ReplyContext {
            override suspend fun say(delta: String) {
                if (firstText && delta.isNotBlank()) {
                    firstText = false
                    devLog("llm first text +${clock() - replyT0}ms")
                }
                splitter.push(delta).forEach { enqueue(it) }
            }

            override suspend fun callTool(name: String, arguments: JsonObject): JsonObject? {
                val id = "cascade_${sessionTag}_${callIds.incrementAndGet()}"
                val result = CompletableDeferred<JsonObject>()
                pendingTools[id] = result
                emit(VolcRealtimeEvent.FunctionCall(id, name, arguments))
                return try {
                    result.await()
                } catch (e: CancellationException) {
                    if (pendingTools.remove(id) != null) orphanedTools[id] = name
                    throw e
                }
            }
        }
        try {
            block(ctx)
            splitter.flush()?.let { enqueue(it) }
        } finally {
            pieces.close()
        }
        player.join()
    }

    private suspend fun play(pieces: Channel<String>) {
        var started = false
        suspend fun send(pcm: ByteArray, piece: String, first: Boolean) {
            if (pcm.isEmpty()) return
            if (!started) {
                if (utteranceAt > 0L) devLog("reply audio starts ${clock() - utteranceAt}ms after last utterance start")
                started = true
                emit(VolcRealtimeEvent.AssistantAudioStarted)
            }
            if (first) shown(piece).takeIf { it.isNotBlank() }?.let { emit(VolcRealtimeEvent.AssistantTranscript(it)) }
            val chunk = OUTPUT_RATE * 2 * chunkMs / 1000
            var at = 0
            while (at < pcm.size) {
                while (audibleUntil - clock() > aheadMs) delay(chunkMs.toLong())
                val end = minOf(pcm.size, at + chunk)
                val bytes = pcm.copyOfRange(at, end)
                at = end
                val now = clock()
                audibleUntil = maxOf(audibleUntil, now) + bytes.size * 1000L / (OUTPUT_RATE * 2)
                emit(VolcRealtimeEvent.Audio(bytes))
            }
        }
        for (piece in pieces) {
            // 句子在 [speakReply] 入队前已按人设改好(自称秘书),这里不再改
            val ttsT0 = clock()
            val cached = if (prefetched.containsKey(piece) || speakStream == null) cachedSpeech(piece) else null
            if (cached == null && speakStream != null) {
                // 边合成边播
                var any = false
                var bytes = 0
                try {
                    speakStream.invoke(ttsText(piece)).collect { part ->
                        val pcm = toOutput(part)
                        if (pcm.isEmpty()) return@collect
                        if (!any) devLog("tts stream first ${clock() - ttsT0}ms: ${piece.take(20)}")
                        send(pcm, piece, first = !any)
                        any = true
                        bytes += pcm.size
                    }
                    devLog("tts stream ${piece.length} chars ${clock() - ttsT0}ms ${bytes}B")
                    failures.set(0)
                    if (any) continue
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    devLog("tts stream failed after ${clock() - ttsT0}ms (audio=$any): ${e.message}")
                    if (any) continue
                }
            }
            val audio = try {
                (cached ?: cachedSpeech(piece) ?: speak(ttsText(piece))).also {
                    devLog("tts ${piece.length} chars ${clock() - ttsT0}ms: ${piece.take(20)}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (fatal(e)) return
                continue
            }
            failures.set(0)
            send(toOutput(audio), piece, first = true)
        }
        if (started) {
            emit(VolcRealtimeEvent.AssistantTextEnded)
            emit(VolcRealtimeEvent.AssistantAudioEnded)
        }
    }

    /** 预合成好的这句(整通电话都可复用);没有或合成失败为 null。 */
    private suspend fun cachedSpeech(piece: String): PcmAudioOut? {
        val d = prefetched[piece] ?: return null
        return try {
            d.await()
        } catch (e: CancellationException) {
            if (d.isCancelled) { prefetched.remove(piece, d); null } else throw e
        } catch (e: Exception) {
            prefetched.remove(piece, d)
            null
        }
    }

    private fun toOutput(audio: PcmAudioOut): ByteArray {
        if (audio.sampleRate == OUTPUT_RATE) return audio.pcm
        val samples = Pcm16.toSamples(audio.pcm)
        return Pcm16.toBytes(Pcm16.resample(samples, audio.sampleRate, OUTPUT_RATE))
    }

    private fun emit(event: VolcRealtimeEvent) {
        if (!closed) out.trySend(event)
    }

    companion object {
        const val INPUT_RATE = 16_000
        const val OUTPUT_RATE = 24_000
        private const val FRAME = INPUT_RATE / 50
        private const val SILENCE_TICK_MS = 500L
        private const val OPENING_GAP_MS = 1_200L
        /** 录音醒来后补问的话(像信号不好时真人会说的)、至少聋了多久才算、醒来后等多久没听到整句就问。 */
        const val MISSED_ASK = "不好意思，刚才信号不太好，您再说一下？"
        /** 模型多久没出第一句才垫话。 */
        const val FILLER_GATE_MS = 700L
        /** 垫话不能连着用同一句时的替补(短、中性、预合成)。 */
        const val ALT_FILLER = "嗯。"
        /** 模型说这句不接(专注规则,见 [PhoneScript.FOCUS_RULE])。 */
        private val IGNORE_MARK = PhoneScript.IGNORE_MARK
        internal fun isIgnore(text: String): Boolean {
            val t = text.trim()
            return t.startsWith(IGNORE_MARK) || t.startsWith("忽略") || t.startsWith("【忽略】")
        }
        private const val MISSED_MIN_DEAF_MS = 4_000L
        private const val MISSED_WAIT_MS = 2_500L

        /** 一段话按朗读切成的句子,预合成缓存按它存取。 */
        internal fun pieces(text: String): List<String> {
            val splitter = SentenceSplitter()
            return splitter.push(text) + listOfNotNull(splitter.flush())
        }
    }
}

/** 通话诊断日志;单测(JVM 上没有 android.util.Log)里静默跳过。 */
private fun devLog(msg: String, tag: String = "MikaCascade") {
    runCatching { android.util.Log.i(tag, msg) }
}
