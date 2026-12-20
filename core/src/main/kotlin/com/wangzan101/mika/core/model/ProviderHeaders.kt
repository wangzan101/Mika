package com.wangzan101.mika.core.model

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/** Metadata attached to provider requests so credentials can be removed on a cross-origin redirect. */
data class ProviderHeadersTag(val names: Set<String>)

/** Header rules shared by provider settings and the HTTP request builder. */
object ProviderHeaderPolicy {
    private val protected = setOf(
        "connection", "content-length", "expect", "host", "keep-alive", "proxy-authenticate",
        "proxy-authorization", "proxy-connection", "te", "trailer", "transfer-encoding", "upgrade",
    )

    fun isNameLegal(name: String): Boolean =
        name.isNotBlank() && name == name.trim() && name.all { isTokenChar(it) } && name.lowercase() !in protected

    fun isValueLegal(value: String): Boolean = ApiKeyText.isHeaderLegal(value)

    fun isLegal(name: String, value: String): Boolean = isNameLegal(name) && isValueLegal(value)

    private fun isTokenChar(c: Char): Boolean = c.code in 0x21..0x7E && c !in "()<>@,;:\\\"/[]?={}"
}

/** Remove provider-specific headers when OkHttp follows a redirect to another origin. */
fun providerHeadersRedirectInterceptor(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val tag = request.tag(ProviderHeadersTag::class.java)
    if (tag == null) return chain.proceed(request)
    val origin = chain.call().request().url
    val sameOrigin = origin.scheme == request.url.scheme && origin.host == request.url.host && origin.port == request.url.port
    if (sameOrigin) return chain.proceed(request)
    val outgoing = request.newBuilder().apply {
        tag.names.forEach(::removeHeader)
        tag(ProviderHeadersTag::class.java, null)
    }.build()
    return chain.proceed(outgoing)
}

internal fun Request.Builder.withHeaders(headers: Map<String, String>): Request.Builder =
    apply {
        headers.forEach { (k, v) -> headerOrReject(k, v) }
        val custom = headers.keys.filterNot { it.equals("User-Agent", ignoreCase = true) }.toSet()
        if (custom.isNotEmpty()) tag(ProviderHeadersTag::class.java, ProviderHeadersTag(custom))
    }
