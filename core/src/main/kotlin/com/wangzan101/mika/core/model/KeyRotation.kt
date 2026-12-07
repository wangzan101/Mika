package com.wangzan101.mika.core.model

import com.wangzan101.mika.core.model.decision.DecisionError
import kotlinx.coroutines.CancellationException

/** 上游拒了这把密钥:HTTP 状态(429 限流;401/403 无效或被封)和它建议的冷却。 */
data class KeyRejection(val status: Int, val retryAfterMs: Long?)

/**
 * 一次逻辑请求按密钥池轮换:[send] 的结果经 [rejectionOf] 判为「这把密钥被拒」时,先交 [rejected]
 * (接线处按状态码记 429 冷却或 401/403 耗尽),再向 [nextKey] 要下一把重发;每把密钥最多试一次,
 * 池里没有别的可用密钥就把最后一次的结果原样交回。预算、取消与网络错误不在这里处理。
 */
suspend fun <T> withKeyRotation(
    nextKey: () -> String?,
    rejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)?,
    rejectionOf: (T) -> KeyRejection?,
    send: suspend (String?) -> T,
): T {
    var key = nextKey()
    val attempted = mutableSetOf(key)
    while (true) {
        val result = send(key)
        val rejection = rejectionOf(result) ?: return result
        if (key == null || rejected == null) return result
        rejected(key, rejection.retryAfterMs, rejection.status)
        val next = nextKey()
        if (next.isNullOrBlank() || !attempted.add(next)) return result
        key = next
    }
}

/**
 * 对话适配器那条路:先把 HTTP 错误按适配器自己的说法映射成 [ModelError]([mapError]),再判这把密钥是不是被拒。
 * 只有真正代表密钥被拒的 [ModelError.Auth] 与 [ModelError.RateLimited](见 [keyRejectionOf])才换密钥;
 * 账号额度用完、没开通这个模型、计划不符、请求参数不对等都直接停下,不把好密钥记成耗尽或冷却。
 * 记账用的状态码照上游原样报(429 冷却、401/403 耗尽;Gemini 对失效密钥的 400 + API_KEY_INVALID 同样是这把不能用),
 * [ModelError.RateLimited] 的 `retryAfterMs` 原样保留。
 */
internal suspend fun requestWithKeyRotation(
    nextKey: () -> String?,
    rejected: ((String, Long?, Int) -> Unit)?,
    mapError: (status: Int, retryAfter: String?, body: String) -> ModelError,
    send: suspend (String?) -> RawResponse,
): RawResponse = withKeyRotation(nextKey, rejected, { response ->
    if (response.status in 200..299) null
    else when (val error = mapError(response.status, response.retryAfter, response.body)) {
        is ModelError.RateLimited -> KeyRejection(429, error.retryAfterMs)
        is ModelError.Auth -> KeyRejection(response.status, null)
        else -> null
    }
}, send)

/**
 * 已经映射成 [ModelError] 抛出来的失败(语音转写、朗读等不经 [RawResponse] 的调用)里,是不是「这把密钥被拒」。
 * 沿 cause 链找:语音层会把 [ModelError] 包一层再抛。和 [requestWithKeyRotation] 认同样的三种状态。
 * 决策模型只把 401/403 映射成 [ModelError.Auth],429 原样记成 [DecisionError.Http],这里一并认。
 * Gemini 对失效密钥回的 400 已在 [ModelHttp.geminiError] 里认成 [ModelError.Auth],同样在这里被耗尽。
 */
fun keyRejectionOf(error: Throwable): KeyRejection? = generateSequence(error) { it.cause }
    .take(MAX_CAUSE_DEPTH)
    .firstNotNullOfOrNull { cause ->
        when (cause) {
            is ModelError.RateLimited -> KeyRejection(429, cause.retryAfterMs)
            is ModelError.Auth -> KeyRejection(401, null)
            is ModelError.Server -> cause.status.takeIf { it in REJECTED_KEY_STATUSES }?.let { KeyRejection(it, null) }
            is DecisionError.Http -> cause.status.takeIf { it in REJECTED_KEY_STATUSES }?.let { KeyRejection(it, null) }
            else -> null
        }
    }

private val REJECTED_KEY_STATUSES = setOf(401, 403, 429)
private const val MAX_CAUSE_DEPTH = 8

/**
 * 不经 [RawResponse]、直接把失败抛出来的调用(图片、朗读、决策、视频等)按密钥池轮换:
 * [send] 抛出的异常经 [keyRejectionOf] 判为「这把密钥被拒」时,先交 [rejected] 记账,再向 [nextKey] 要下一把重发;
 * 每把密钥最多试一次,池里没有别的可用密钥就把最后一次的异常原样抛回。别的异常(预算、取消、网络、参数)照常抛。
 * [mayRetry] 为假时(比如流式朗读已经交出了声音)不再换密钥重发,异常原样抛出。
 */
suspend fun <T> withKeyRotationOnFailure(
    nextKey: () -> String?,
    rejected: ((key: String, retryAfterMs: Long?, status: Int) -> Unit)?,
    mayRetry: () -> Boolean = { true },
    send: suspend (String?) -> T,
): T {
    var key = nextKey()
    val attempted = mutableSetOf(key)
    while (true) {
        val failure = try {
            return send(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e
        }
        val rejection = keyRejectionOf(failure)
        if (rejection == null || key == null || rejected == null || !mayRetry()) throw failure
        rejected(key, rejection.retryAfterMs, rejection.status)
        val next = nextKey()
        if (next.isNullOrBlank() || !attempted.add(next)) throw failure
        key = next
    }
}
