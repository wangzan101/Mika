package com.wangzan101.mika.voice.vendors

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class VendorHttpTest {
    /** 响应头已经到了、正文还在慢慢下:这时取消(合成超时、停止朗读),读要马上停、连接要关,而不是等正文读完。 */
    @Test fun cancellationAfterHeadersStopsTheBodyRead() = runBlocking {
        MockWebServer().use { server ->
            // 头立刻到;正文每 500 毫秒来一个字节,读完要 5 秒
            server.enqueue(MockResponse().setBody("0123456789").throttleBody(1, 500, TimeUnit.MILLISECONDS))
            // 读的失败留在子协程里:要证明的是「取消之后它多久结束」,别让晚到的 IO 异常盖过断言
            val pending = async(Dispatchers.IO) { runCatching { VendorHttp.bytes(Request.Builder().url(server.url("/")).build(), OkHttpClient()) } }
            checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            delay(1_500) // 头已经到了,正文也来了几个字节:调用方正阻塞在读里
            pending.cancel()
            val ended = withTimeoutOrNull(1_000) { pending.join(); true } ?: false
            assertTrue("cancelled with the headers already in, but the call kept reading the body for the rest of it", ended)
            assertTrue(pending.isCancelled)
        }
    }
}
