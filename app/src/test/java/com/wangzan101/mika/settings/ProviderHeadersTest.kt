package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.ProviderHeaderPolicy
import com.wangzan101.mika.core.model.ProviderHeadersTag
import com.wangzan101.mika.core.model.providerHeadersRedirectInterceptor
import java.io.File
import javax.crypto.KeyGenerator
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderHeadersTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmKeyCipher { key }

    @Test fun `header policy rejects invalid names values and transport headers`() {
        assertTrue(ProviderHeaderPolicy.isLegal("X-Gateway-Key", "value"))
        assertFalse(ProviderHeaderPolicy.isNameLegal("Bad Header"))
        assertFalse(ProviderHeaderPolicy.isValueLegal("line\r\nbreak"))
        assertFalse(ProviderHeaderPolicy.isNameLegal("Content-Length"))
        assertFalse(ProviderHeaderPolicy.isNameLegal("Host"))
    }

    @Test fun `api key placeholder resolves and disabled headers stay absent`() {
        val headers = listOf(
            ProviderHttpHeader("X-API-Key", "{{apiKey}}"),
            ProviderHttpHeader("X-Off", "hidden", enabled = false),
        )
        assertEquals(mapOf("X-API-Key" to "secret"), ProviderHttpHeaders.resolve(headers, "secret"))
        assertTrue(ProviderHttpHeaders.resolve(headers, null).isEmpty())
    }

    @Test fun `header values are encrypted and provider deletion removes them`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "provider-headers-${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(dir, "provider-headers.json")
            val secrets = ProviderHeaderSecrets(file, cipher)
            val headers = listOf(ProviderHttpHeader("X-Secret", "do-not-publish"))
            secrets.set("p1", headers) { file.writeText(it) }
            assertFalse(file.readText().contains("do-not-publish"))
            assertEquals(headers, secrets.get("p1"))
            secrets.remove("p1") { file.writeText(it) }
            assertTrue(secrets.get("p1").isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `provider headers are merged into provider client headers`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "provider-store-${System.nanoTime()}").apply { mkdirs() }
        try {
            val store = ProviderStore(dir, cipher)
            val provider = store.connect("Gateway", ProviderConfig.Kind.OpenAiCompat, "https://gateway.test/v1", "api-key", emptyList())
            store.setProviderHeaders(provider.id, listOf(ProviderHttpHeader("X-Gateway-Key", "{{apiKey}}")))
            assertEquals("api-key", store.clientHeaders(provider)["X-Gateway-Key"])
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `removing a provider clears its encrypted headers`() {
        val dir = File(System.getProperty("java.io.tmpdir"), "provider-remove-${System.nanoTime()}").apply { mkdirs() }
        try {
            val store = ProviderStore(dir, cipher)
            val provider = store.connect("Gateway", ProviderConfig.Kind.OpenAiCompat, "https://gateway.test/v1", "api-key", emptyList())
            store.setProviderHeaders(provider.id, listOf(ProviderHttpHeader("X-Secret", "secret")))
            store.removeProvider(provider.id)
            assertTrue(store.providerHeaders(provider.id).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `cross origin redirects remove provider headers`() {
        val origin = MockWebServer()
        val destination = MockWebServer()
        try {
            origin.start()
            destination.start()
            origin.enqueue(MockResponse().setResponseCode(302).setHeader("Location", destination.url("/next")))
            destination.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            val client = OkHttpClient.Builder().addNetworkInterceptor { chain -> providerHeadersRedirectInterceptor(chain) }.build()
            val request = Request.Builder().url(origin.url("/start"))
                .header("X-Secret", "secret")
                .tag(ProviderHeadersTag::class.java, ProviderHeadersTag(setOf("X-Secret")))
                .build()
            client.newCall(request).execute().use { response -> assertEquals(200, response.code) }
            assertEquals(null, destination.takeRequest().getHeader("X-Secret"))
        } finally {
            origin.shutdown()
            destination.shutdown()
        }
    }
}
