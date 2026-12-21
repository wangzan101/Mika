package com.wangzan101.mika.voice.vendors

import com.wangzan101.mika.calls.CallRealtimeProvider
import com.wangzan101.mika.calls.CallRealtimeSession
import com.wangzan101.mika.calls.CallVoiceProfile
import com.wangzan101.mika.calls.VolcRealtimeCredentials
import com.wangzan101.mika.calls.VolcRealtimeEvent
import com.wangzan101.mika.calls.VolcRealtimeException
import com.wangzan101.mika.calls.VolcRealtimeProtocol
import com.wangzan101.mika.calls.VolcRealtimeProtocol.string
import com.wangzan101.mika.core.frontdesk.DeskToolSet
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.voice.model.RealtimeProtocol
import com.wangzan101.mika.voice.model.ResolvedVoiceModel
import com.wangzan101.mika.voice.model.adapters.ConfiguredRealtimeProvider
import com.wangzan101.mika.voice.model.adapters.RealtimeAdapter
import com.wangzan101.mika.voice.model.adapters.realtimeBinding
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Google Gemini Live (BidiGenerateContent): one WebSocket per call. Every frame — both directions —
 * is a JSON message; the server additionally frames its JSON replies as binary WebSocket frames,
 * so the receiver decodes both. The mic goes up as base64 s16le mono 16 kHz chunks inside
 * `realtimeInput.audio` (the API rejects raw binary client frames); the reply comes back as base64
 * 24 kHz PCM inside `serverContent.modelTurn`. The API key rides in the `key` query parameter, so
 * a blank key fails with [VolcRealtimeException.Kind.AUTH] before the socket opens.
 */
internal object GeminiLiveProtocol {
    const val ENDPOINT = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val DEFAULT_VOICE = "Kore"

    /** The Live API speaks 24 kHz PCM out, like the Volc and OpenAI realtime protocols. */
    const val OUTPUT_RATE = 24_000
    const val MAX_FRAME_CHARS = 1024 * 1024
    // Live parts observed around 5.7 KB; the cap only rejects absurd frames, it is not a chunk size.
    const val MAX_AUDIO_BYTES = OUTPUT_RATE * 2 * 4 // Four seconds of audio in one part at most.

    /**
     * Sent right after the socket opens; only fields the Live API documents go in here.
     * [toolSpecs] are the desk tools in Volc/OpenAI shape ({type,function,name,description,parameters});
     * the Live API wants them as `setup.tools[].functionDeclarations` without the `type` wrapper.
     */
    fun setup(model: String, systemPrompt: String, voice: String, toolSpecs: List<JsonObject> = emptyList()): String = buildJsonObject {
        putJsonObject("setup") {
            put("model", "models/$model")
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                if (voice.isNotBlank()) putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") {
                        putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) }
                    }
                }
            }
            if (toolSpecs.isNotEmpty()) putJsonArray("tools") {
                add(buildJsonObject {
                    putJsonArray("functionDeclarations") {
                        toolSpecs.forEach { spec -> add(declaration(spec)) }
                    }
                })
            }
            // Without these, serverContent.inputTranscription/outputTranscription never arrive and
            // the call UI has no captions. Empty objects = defaults (auto language detection).
            putJsonObject("inputAudioTranscription") { }
            putJsonObject("outputAudioTranscription") { }
            if (systemPrompt.isNotBlank()) putJsonObject("systemInstruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", systemPrompt) }) }
            }
        }
    }.toString()

    /**
     * Volc-shaped spec ({type,function,name,description,parameters}) to a Live API
     * FunctionDeclaration. The `type` wrapper goes away and the strict parameters Schema only keeps
     * keys it knows — the server 1007-closes the socket on unknown ones (additionalProperties).
     */
    private fun declaration(spec: JsonObject): JsonObject = buildJsonObject {
        spec.forEach { (key, value) ->
            when {
                key == "type" -> Unit
                key == "parameters" -> (value as? JsonObject)?.let { params ->
                    putJsonObject("parameters") {
                        params.forEach { (pkey, pvalue) ->
                            if (pkey in PARAMETER_KEYS) put(pkey, pvalue)
                        }
                    }
                }
                else -> put(key, value)
            }
        }
    }

    private val PARAMETER_KEYS = setOf(
        "type", "properties", "required", "description", "items", "enum", "format",
    )

    /** Typed words into the live session; the model answers them like it would spoken words. */
    fun userText(text: String): String = buildJsonObject {
        putJsonObject("realtimeInput") { put("text", text) }
    }.toString()

    /** Mic audio as a base64 blob; the live API rejects raw binary WS frames from the client. */
    fun userAudio(pcm: ByteArray, byteCount: Int): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject("audio") {
                put("mimeType", "audio/pcm;rate=16000")
                put("data", Base64.getEncoder().encodeToString(pcm.copyOf(byteCount)))
            }
        }
    }.toString()

    fun parse(text: String): JsonObject? {
        if (text.length > MAX_FRAME_CHARS) return null
        return try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** One `functionCall` part ({id?, name, args}); null when the part carries no usable call. */
    fun functionCall(part: JsonObject?): JsonObject? =
        (part?.get("functionCall") as? JsonObject)?.takeIf { it.string("name") != null }

    /** The client's half of a tool call: {toolResponse:{functionResponses:[{id?,name,response}]}}. */
    fun toolResponse(callId: String, name: String, result: JsonObject): String = buildJsonObject {
        putJsonObject("toolResponse") {
            putJsonArray("functionResponses") {
                add(buildJsonObject {
                    put("id", callId)
                    put("name", name)
                    put("response", result)
                })
            }
        }
    }.toString()

    /** One `inlineData` part: decoded PCM when it is audio, null for anything else. */
    fun audio(inline: JsonObject): ByteArray? {
        if (!inline.string("mimeType").orEmpty().startsWith("audio/pcm")) return null
        val data = inline.string("data") ?: return null
        if (data.length > (MAX_AUDIO_BYTES + 2) / 3 * 4) return null
        return try {
            Base64.getDecoder().decode(data).takeIf { it.size in 1..MAX_AUDIO_BYTES && it.size % 2 == 0 }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Opens one BidiGenerateContent session and never retries it automatically. */
class GeminiLiveRealtimeClient internal constructor(
    http: OkHttpClient,
    private val connectTimeoutMs: Long = 10_000,
    /** Desk tools declared to the model; the same set the Volc/OpenAI realtime paths attach. */
    private val tools: List<JsonObject> = DeskTools.specs(DeskToolSet.User),
) : CallRealtimeProvider {
    constructor() : this(defaultHttp)

    private val client = http.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()

    // The desk tools ride the setup frame as function declarations; [enablePhoneDtmf] and
    // [languageTag] stay ignored (no keypad channel on the Live API).
    override suspend fun connect(
        profile: CallVoiceProfile,
        credentials: VolcRealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean,
        languageTag: String?,
    ): CallRealtimeSession {
        val apiKey = credentials.apiKey
        if (apiKey.isBlank()) throw VolcRealtimeException(VolcRealtimeException.Kind.AUTH)
        val rawEndpoint = profile.endpoint.trim().ifBlank { GeminiLiveProtocol.ENDPOINT }
        // OkHttp's HttpUrl parses http/https only; its WebSocket client upgrades an https URL to
        // wss internally (verified: HttpUrl.parse("wss://…") is null, https gives a 101 switch).
        val endpoint = when {
            rawEndpoint.startsWith("wss://") -> "https://" + rawEndpoint.removePrefix("wss://")
            rawEndpoint.startsWith("ws://") -> "http://" + rawEndpoint.removePrefix("ws://")
            else -> rawEndpoint
        }
        val url = (endpoint.toHttpUrlOrNull() ?: throw VolcRealtimeException(VolcRealtimeException.Kind.PROVIDER))
            .newBuilder().addQueryParameter("key", apiKey).build()
        val session = GeminiLiveSession(profile.model, profile.speaker, systemPrompt, tools)
        try {
            session.attach(client.newWebSocket(Request.Builder().url(url).build(), session.listener))
            if (withTimeoutOrNull(connectTimeoutMs) { session.awaitReady() } == null) {
                session.abort(VolcRealtimeException(VolcRealtimeException.Kind.TIMEOUT))
                throw VolcRealtimeException(VolcRealtimeException.Kind.TIMEOUT)
            }
            return session
        } catch (error: CancellationException) {
            session.abort(VolcRealtimeException(VolcRealtimeException.Kind.NETWORK))
            throw error
        } catch (error: Exception) {
            val safe = error as? VolcRealtimeException ?: VolcRealtimeException(VolcRealtimeException.Kind.NETWORK)
            session.abort(safe)
            throw safe
        }
    }

    companion object {
        private val defaultHttp = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * One live session. Mic PCM goes up as base64 `realtimeInput.audio` frames; everything the server
 * says arrives as JSON (often framed as binary WebSocket messages): `setupComplete` readies the
 * session, `serverContent` carries the model turn (audio, transcripts, interruption and turn
 * completion), and an `error` frame or a bad close fails the session.
 */
internal class GeminiLiveSession(
    private val model: String,
    private val speaker: String,
    private val systemPrompt: String,
    private val tools: List<JsonObject>,
) : CallRealtimeSession {
    private enum class Phase { CONNECTING, ACTIVE, ENDED }
    private var phase = Phase.CONNECTING
    private var socket: WebSocket? = null
    @Volatile private var muted = false
    private val ready = CompletableDeferred<Unit>()
    private val output = Channel<VolcRealtimeEvent>(32)
    private var terminal: VolcRealtimeEvent = VolcRealtimeEvent.Closed
    /** The running user transcript; finalized when the server marks the turn complete. */
    private var userTranscript = StringBuilder()
    private var audioActive = false
    /** Outstanding tool calls: call id to tool name, so [sendToolResult] can name the response. */
    private val pendingToolCalls = mutableMapOf<String, String>()
    private var toolCallCounter = 0

    /** Single consumer; the terminal event arrives after the channel closes. */
    override val events: Flow<VolcRealtimeEvent> = flow {
        for (event in output) emit(event)
        emit(terminal)
    }

    internal val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = opened(webSocket)
        override fun onMessage(webSocket: WebSocket, text: String) = received(text)
        // Verified against the live API: the server frames every JSON message as a BINARY frame.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = received(bytes.utf8())
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = closing(webSocket, code)
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = socketClosed(code)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code
            response?.close()
            val kind = when (code) {
                401, 403 -> VolcRealtimeException.Kind.AUTH
                429 -> VolcRealtimeException.Kind.RATE_LIMITED
                null -> VolcRealtimeException.Kind.NETWORK
                else -> VolcRealtimeException.Kind.PROVIDER
            }
            abort(VolcRealtimeException(kind, code?.toLong()))
        }
    }

    internal suspend fun awaitReady() = ready.await()

    @Synchronized internal fun attach(webSocket: WebSocket) {
        if (phase == Phase.ENDED) webSocket.cancel() else socket = webSocket
    }

    @Synchronized private fun opened(webSocket: WebSocket) {
        if (phase != Phase.CONNECTING) { webSocket.cancel(); return }
        socket = webSocket
        send(GeminiLiveProtocol.setup(model, systemPrompt, speaker, tools))
    }

    /**
     * Accepts raw 16 kHz mono PCM16 LE. Verified against the live API: raw binary WS frames are
     * rejected ("Invalid JSON payload"), so each chunk rides as a base64 `realtimeInput.audio`
     * blob inside a JSON frame.
     */
    @Synchronized override fun sendPcm16(bytes: ByteArray, byteCount: Int): Boolean {
        if (phase != Phase.ACTIVE || byteCount !in 2..VolcRealtimeProtocol.MAX_INPUT_BYTES ||
            byteCount > bytes.size || byteCount % 2 != 0) return false
        if (muted) return true // Drop frames while muted; keep the caller's cadence.
        return send(GeminiLiveProtocol.userAudio(bytes, byteCount))
    }

    /**
     * The Live API has no read-aloud channel: the greeting, the farewell and typed words all go in
     * as live text and the model answers them in its own voice.
     */
    @Synchronized override fun sendGreeting(text: String): Boolean = sendText(text)

    @Synchronized override fun sendUserText(text: String): Boolean = sendText(text)

    private fun sendText(text: String): Boolean {
        if (phase != Phase.ACTIVE || text.isBlank() || text.length > MAX_TEXT_CHARS) return false
        return send(GeminiLiveProtocol.userText(text))
    }

    @Synchronized override fun setMuted(muted: Boolean): Boolean {
        if (phase != Phase.ACTIVE) return false
        this.muted = muted
        return true
    }

    /** The protocol has no goodbye frame: cancel the socket and settle the session. */
    @Synchronized override fun close() {
        end(null, cancelSocket = true)
    }

    @Synchronized internal fun abort(error: VolcRealtimeException) {
        end(error, cancelSocket = true)
    }

    @Synchronized private fun received(text: String) {
        if (phase == Phase.ENDED) return
        val frame = GeminiLiveProtocol.parse(text) ?: return // Unparsable text is ignored, not fatal.
        if (phase == Phase.CONNECTING) {
            when {
                frame.containsKey("setupComplete") -> {
                    phase = Phase.ACTIVE
                    ready.complete(Unit)
                }
                frame["error"] != null -> abort(errorOf(frame))
            }
            return
        }
        val error = frame["error"] as? JsonObject
        if (error != null) {
            abort(errorOf(frame))
            return
        }
        // Function calls can arrive as their own top-level frame too, not only inside modelTurn.
        (frame["toolCall"] as? JsonObject)?.let { handleToolCallFrame(it); return }
        val content = frame["serverContent"] as? JsonObject ?: return
        handleServerContent(content)
    }

    /** {functionCalls:[{id?,name,args},…]} — one event per call. */
    private fun handleToolCallFrame(toolCall: JsonObject) {
        ((toolCall["functionCalls"] as? JsonArray).orEmpty()).forEach { element ->
            emitFunctionCall(element as? JsonObject)
        }
    }

    /** Registers one model tool call and publishes it; the id rides back with the response. */
    private fun emitFunctionCall(call: JsonObject?) {
        val name = call?.string("name") ?: return
        val id = call.string("id") ?: "gemini-tool-%d".format(++toolCallCounter)
        pendingToolCalls[id] = name
        publish(VolcRealtimeEvent.FunctionCall(id, name, (call["args"] as? JsonObject) ?: JsonObject(emptyMap())))
    }

    /** One tool result per call id, in the Live API's toolResponse shape. */
    @Synchronized override fun sendToolResult(callId: String, result: JsonObject): Boolean {
        val name = pendingToolCalls[callId] ?: return false
        if (result.toString().length > VolcRealtimeProtocol.MAX_TOOL_RESULT_CHARS) return false
        pendingToolCalls.remove(callId)
        return send(GeminiLiveProtocol.toolResponse(callId, name, result))
    }

    private fun handleServerContent(content: JsonObject) {
        // modelTurn audio: base64 PCM16 at 24 kHz; the first chunk of a turn opens the audio lane.
        val parts = ((content["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
        for (element in parts) {
            val part = element as? JsonObject ?: continue
            (part["inlineData"] as? JsonObject)?.let { inline ->
                val pcm = GeminiLiveProtocol.audio(inline) ?: return@let
                if (!audioActive) {
                    audioActive = true
                    publish(VolcRealtimeEvent.AssistantAudioStarted)
                }
                publish(VolcRealtimeEvent.Audio(pcm))
            }
            GeminiLiveProtocol.functionCall(part)?.let { emitFunctionCall(it) }
        }
        // Transcripts ride inside objects: interimInputTranscription updates while the user talks,
        // inputTranscription finalizes each spoken chunk, outputTranscription mirrors the model.
        // Each one replaces the running user transcript; turnComplete finalizes it.
        transcriptOf(content, "interimInputTranscription")?.let { publishUserTranscript(it) }
        transcriptOf(content, "inputTranscription")?.let { publishUserTranscript(it) }
        transcriptOf(content, "outputTranscription")?.takeIf { it.isNotEmpty() }?.let {
            publish(VolcRealtimeEvent.AssistantTranscript(it))
        }
        if ((content["interrupted"] as? JsonPrimitive)?.booleanOrNull == true) {
            audioActive = false
            publish(VolcRealtimeEvent.AssistantInterrupted)
        }
        if ((content["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) {
            val text = userTranscript.toString()
            userTranscript.setLength(0)
            if (text.isNotBlank()) {
                publish(VolcRealtimeEvent.UserTranscript(text, isFinal = true, isCompleteFinal = true))
            }
            publish(VolcRealtimeEvent.UserSpeechEnded)
            publish(VolcRealtimeEvent.AssistantTextEnded)
            if (audioActive) {
                audioActive = false
                publish(VolcRealtimeEvent.AssistantAudioEnded)
            }
        }
    }

    /** Reads `{text: ...}` off a nested transcription object; null when absent or not text. */
    private fun transcriptOf(content: JsonObject, key: String): String? =
        (content[key] as? JsonObject)?.string("text")

    /** Replaces the running user transcript with [text] and publishes it as non-final. */
    private fun publishUserTranscript(text: String) {
        if (text.isEmpty()) return
        userTranscript.setLength(0)
        userTranscript.append(text, 0, minOf(MAX_TRANSCRIPT_CHARS, text.length))
        publish(VolcRealtimeEvent.UserTranscript(userTranscript.toString(), isFinal = false))
    }

    private fun errorOf(frame: JsonObject): VolcRealtimeException {
        val code = VolcRealtimeProtocol.errorCode(frame)
        val kind = when (code) {
            401L, 403L -> VolcRealtimeException.Kind.AUTH
            429L -> VolcRealtimeException.Kind.RATE_LIMITED
            else -> VolcRealtimeException.Kind.PROVIDER
        }
        return VolcRealtimeException(kind, code)
    }

    @Synchronized private fun closing(webSocket: WebSocket, code: Int) {
        if (phase == Phase.ENDED) return
        if (code != 1000) {
            abort(VolcRealtimeException(VolcRealtimeException.Kind.NETWORK, code.toLong()))
            return
        }
        webSocket.close(1000, null)
    }

    @Synchronized private fun socketClosed(code: Int) {
        end(if (code == 1000) null else VolcRealtimeException(VolcRealtimeException.Kind.NETWORK, code.toLong()))
    }

    private fun publish(event: VolcRealtimeEvent) {
        if (phase == Phase.ACTIVE && output.trySend(event).isFailure) {
            end(VolcRealtimeException(VolcRealtimeException.Kind.BACKPRESSURE), cancelSocket = true)
        }
    }

    private fun send(frame: String): Boolean {
        val connection = socket
        if (connection != null && connection.queueSize() + frame.length <= MAX_SEND_QUEUE_BYTES &&
            connection.send(frame)) return true
        return sendFailed(connection, frame.length)
    }

    private fun sendFailed(connection: WebSocket?, size: Int): Boolean {
        val kind = if (connection != null && connection.queueSize() + size > MAX_SEND_QUEUE_BYTES) {
            VolcRealtimeException.Kind.BACKPRESSURE
        } else {
            VolcRealtimeException.Kind.NETWORK
        }
        abort(VolcRealtimeException(kind))
        return false
    }

    @Synchronized private fun end(error: VolcRealtimeException?, cancelSocket: Boolean = false) {
        if (phase == Phase.ENDED) return
        phase = Phase.ENDED
        val connection = socket
        socket = null
        if (cancelSocket) connection?.cancel()
        terminal = error?.let(VolcRealtimeEvent::Failed) ?: VolcRealtimeEvent.Closed
        output.close()
        ready.completeExceptionally(error ?: VolcRealtimeException(VolcRealtimeException.Kind.NETWORK))
    }

    private companion object {
        const val MAX_SEND_QUEUE_BYTES = 32 * 1024 // Well below OkHttp's 16 MiB default WebSocket queue.
        const val MAX_TRANSCRIPT_CHARS = 16_384
        const val MAX_TEXT_CHARS = 1024
    }
}

/** Routes a Gemini Live catalog model to [GeminiLiveRealtimeClient]; the account key rides in the URL. */
class GeminiLiveRealtimeAdapter(
    private val delegate: CallRealtimeProvider = GeminiLiveRealtimeClient(),
) : RealtimeAdapter {
    override val protocol = RealtimeProtocol.GeminiLive
    override fun create(model: ResolvedVoiceModel): CallRealtimeProvider =
        ConfiguredRealtimeProvider(model, model.realtimeBinding(protocol), delegate)
}