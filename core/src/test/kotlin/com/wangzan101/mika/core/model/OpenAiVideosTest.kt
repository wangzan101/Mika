package com.wangzan101.mika.core.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** OpenAI 视频接口(Videos API)的声明对照官方文档:seconds 4/8/12,size 宽x高。 */
class OpenAiVideosTest {
    @Test fun servesOnlyTheOfficialOpenAiAddress() {
        assertTrue(OpenAiVideos.serves("https://api.openai.com/v1"))
        assertTrue(OpenAiVideos.serves(" https://api.openai.com/v1/ "))
        // 以 /v1 结尾的「OpenAI 兼容」地址大多没有 /videos,不认
        assertFalse(OpenAiVideos.serves("https://relay.example.com/v1/"))
        assertFalse(OpenAiVideos.serves("https://api.moonshot.cn/v1"))
        assertFalse(OpenAiVideos.serves("https://api.openai.com.evil.example/v1"))
        assertFalse(OpenAiVideos.serves("http://api.openai.com/v1"))
        assertFalse(OpenAiVideos.serves("https://api.deepseek.com"))
        assertFalse(OpenAiVideos.serves("https://relay.example.com/api/v3"))
        assertFalse(OpenAiVideos.serves("not a url"))
        // 方舟官方地址排在前面,仍走 Seedance
        assertSame(ArkSeedance, VideoBackends.forBaseUrl("https://ark.cn-beijing.volces.com/api/v3"))
        assertSame(OpenAiVideos, VideoBackends.of("openai-videos"))
    }

    @Test fun secondsSnapToTheDocumentedValues() {
        assertEquals(listOf(4, 4, 8, 8, 12, 12), listOf(1, 5, 6, 9, 10, 30).map(OpenAiVideos::seconds))
    }

    @Test fun sizesFollowAspectAndResolution() {
        assertEquals("1280x720", OpenAiVideos.size("16:9", "720p"))
        assertEquals("720x1280", OpenAiVideos.size("9:16", "720p"))
        assertEquals("1792x1024", OpenAiVideos.size("16:9", "1080p"))
        assertEquals(setOf("720p"), OpenAiVideos.capabilities("sora-2").resolutions)
        assertEquals(setOf("720p", "1080p"), OpenAiVideos.capabilities("sora-2-pro").resolutions)
        assertEquals(4..12, OpenAiVideos.capabilities("sora-2").durations)
    }

    @Test fun cancellationStopsInFlightVideoDownload() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/v1").toString().trimEnd('/')
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"vid-1"}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"vid-1","status":"completed"}"""))
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("fake-video-bytes")
                    .setBodyDelay(2, TimeUnit.SECONDS),
            )
            val downloadHeaders = CompletableDeferred<Unit>()
            val downloadCanceled = AtomicBoolean(false)
            val http = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun responseHeadersEnd(call: Call, response: Response) {
                    if (call.request().url.encodedPath.endsWith("/content")) downloadHeaders.complete(Unit)
                }

                override fun canceled(call: Call) {
                    if (call.request().url.encodedPath.endsWith("/content")) downloadCanceled.set(true)
                }
            }).build()
            val model = OpenAiVideosModel(base, "sk-test", "sora-2", OpenAiVideos.capabilities("sora-2"), http, pollMs = 1L)
            val job = async { model.generate(VideoRequest("a sunset", 4, "16:9", "720p")) }
            withTimeout(3_000L) { downloadHeaders.await() }
            job.cancel()
            withTimeout(1_000L) { job.join() }
            assertTrue("expected video download OkHttp call to be canceled", downloadCanceled.get())
        }
    }

    @Test fun rejectsDeclaredOversizedVideoBeforeReadingBody() = runBlocking {
        MockWebServer().use { server ->
            val base = server.url("/v1").toString().trimEnd('/')
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"vid-2"}"""))
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"id":"vid-2","status":"completed"}"""))
            server.enqueue(
                MockResponse()
                    .setBody("short")
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Length", "300000001")
                    .setBodyDelay(2, TimeUnit.SECONDS),
            )
            val model = OpenAiVideosModel(base, "sk-test", "sora-2", OpenAiVideos.capabilities("sora-2"), OkHttpClient(), pollMs = 1L)
            val error = withTimeout(1_000L) {
                runCatching { model.generate(VideoRequest("a huge video", 4, "16:9", "720p")) }.exceptionOrNull()
            }
            assertTrue("expected VideoModelError.BadResponse, got $error", error is VideoModelError.BadResponse)
        }
    }
}
