package com.wangzan101.mika.browser

import android.webkit.WebView
import com.wangzan101.mika.cap.web.BlobChunks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import java.util.UUID
import kotlin.coroutines.resume

/**
 * 用户浏览器里的 blob: 下载:blob: 网址只有页面自己读得到,页面脚本读成 base64 放在临时的窗口变量里,
 * App 分段取回,取完即删(与 Agent 下载同一套:每段至多 [BlobChunks.CHUNK] 字,长度与大小上限见 [BlobChunks])。
 * 只有点下载时才注入这一小段脚本,不留到别的页面。也可问页面要链接上给的下载名(`<a download>`)。
 */
internal object BlobRead {
    private const val POLL_MS = 100L
    /** 读整份内容(放开读、等页面读、分段取回、问类型)的总时限。 */
    private const val TIMEOUT_MS = 30_000L
    /** 一次 evaluateJavascript 的时限:标签已关、渲染进程没了时回调不会来。 */
    private const val CALL_TIMEOUT_MS = 5_000L
    /** 页面回来的字先按长度卡一刀,再交给 JSONArray 解析(恶意页面可能回超大的东西)。 */
    private const val MAX_POLL_CHARS = 64
    private const val MAX_MIME_CHARS = 256
    private const val MAX_NAME_CHARS = 1024
    /** 一段 base64 的页面回话最长这么多字(编码后的引号与转义也留了余量)。 */
    internal const val CHUNK_REPLY_LIMIT = BlobChunks.CHUNK * 2 + 64
    /** 页面给的下载名最长留这么多字才去清洗(名字最终还会被 [DownloadNames] 截到更短)。 */
    private const val MAX_DOWNLOAD_NAME_CHARS = 255
    /** 很长的 data: 网址不拿去和链接比。 */
    private const val MAX_NAMED_URL_CHARS = 100_000
    private const val MAX_LINKS = 500

    sealed interface Result {
        class Ok(val mime: String?, val bytes: ByteArray) : Result

        /** [error] 是原因:too_large、unreadable。 */
        class Failed(val error: String) : Result
    }

    /** 读出 [url] 的内容;页面读不到、超时或超过 [maxBytes] 时给原因。 */
    suspend fun read(view: WebView, url: String, maxBytes: Long): Result {
        val store = storeName()
        val token = UUID.randomUUID().toString()
        try {
            // 放开读也放进总时限:页面卡住不回调时不会一直等
            return withTimeoutOrNull(TIMEOUT_MS) { readWithin(view, store, token, url, maxBytes) }
                ?: Result.Failed(BlobChunks.UNREADABLE)
        } finally {
            // 取完(或中途放弃、超时)让页面丢掉内容;不挂起,协程已取消也照样清
            cleanup(view, store, token)
        }
    }

    private suspend fun readWithin(view: WebView, store: String, token: String, url: String, maxBytes: Long): Result {
        if (unquote(evaluate(view, startScript(store, token, url, maxBytes)), MAX_POLL_CHARS) != "true") {
            return Result.Failed(BlobChunks.UNREADABLE)
        }
        val arrived = awaitLength(view, store, token) ?: return Result.Failed(BlobChunks.UNREADABLE)
        val length = arrived as? Int ?: return arrived as Result.Failed
        val chunks = BlobChunks(length, maxBytes)
        chunks.refusal()?.let { return Result.Failed(it) }
        while (!chunks.complete) {
            val part = unquote(evaluate(view, chunkScript(store, token, chunks.received)), CHUNK_REPLY_LIMIT)
                ?: return Result.Failed(BlobChunks.UNREADABLE)
            if (part.isEmpty()) break
            chunks.add(part)?.let { return Result.Failed(it) }
        }
        // 整份内容的 base64 解码放到后台,不卡界面
        return when (val o = withContext(Dispatchers.Default) { chunks.finish() }) {
            is BlobChunks.Outcome.Ok ->
                Result.Ok(unquote(evaluate(view, mimeScript(store, token)), MAX_MIME_CHARS)?.ifBlank { null }, o.bytes)
            is BlobChunks.Outcome.Failed -> Result.Failed(o.error)
        }
    }

    /** 页面在指向 [url] 的链接上给的下载名(`<a download>`);没有、读不到或 [url] 很长时为 null。 */
    suspend fun downloadName(view: WebView, url: String): String? =
        withTimeoutOrNull(CALL_TIMEOUT_MS) { pageName(view, url) }

    private suspend fun pageName(view: WebView, url: String): String? {
        if (url.length > MAX_NAMED_URL_CHARS) return null
        val raw = unquote(evaluate(view, nameScript(url)), MAX_NAME_CHARS) ?: return null
        // 名字是网页给的:先截到有界长度再去清洗,免得超长属性在界面线程上做长字符串处理
        return raw.take(MAX_DOWNLOAD_NAME_CHARS).ifBlank { null }
    }

    /**
     * 清掉页面上的临时内容:中止还没结束的 fetch / FileReader,再删窗口变量。
     * 必须在主线程调 evaluateJavascript;协程取消了也照样做完(用 NonCancellable 进主线程)。
     */
    private suspend fun cleanup(view: WebView, store: String, token: String) {
        val js = doneScript(store, token)
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            runCatching { view.evaluateJavascript(js, null) }
        }
    }

    /** 等页面读完;读完给长度(Int),读失败给原因。 */
    private suspend fun awaitLength(view: WebView, store: String, token: String): Any? {
        while (true) {
            val status = unquote(evaluate(view, pollScript(store, token)), MAX_POLL_CHARS) ?: return null
            when {
                status == "P" -> delay(POLL_MS)
                status.startsWith("K") -> return status.removePrefix("K").toIntOrNull() ?: Result.Failed(BlobChunks.UNREADABLE)
                status.startsWith("E") -> return Result.Failed(status.removePrefix("E").ifEmpty { BlobChunks.UNREADABLE })
                else -> return Result.Failed(BlobChunks.UNREADABLE)
            }
        }
    }

    private suspend fun evaluate(view: WebView, js: String): String? = withTimeoutOrNull(CALL_TIMEOUT_MS) {
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<String?> { c ->
                try {
                    view.evaluateJavascript(js) { if (c.isActive) c.resume(it) }
                } catch (_: Exception) {
                    if (c.isActive) c.resume(null)
                }
            }
        }
    }

    /** evaluateJavascript 回的是 JSON 字面量:字符串带引号,空结果是 null。超长的先当没读到,不交给 JSONArray。 */
    private fun unquote(raw: String?, maxChars: Int): String? {
        val bounded = boundedRaw(raw, maxChars) ?: return null
        return runCatching { JSONArray("[$bounded]").optString(0) }.getOrNull()
    }

    /**
     * 页面回来的字先按长度卡一刀,再交给解析:超过 [maxChars](或空结果)时为 null。
     * 恶意页面可能回一段超大的东西,不能把它整个交给主线程上的 JSONArray。
     */
    internal fun boundedRaw(raw: String?, maxChars: Int): String? =
        raw?.takeIf { it != "null" && it.length <= maxChars }

    private fun storeName() = "_" + UUID.randomUUID().toString().replace("-", "").take(16)

    /** 网址、令牌按 JSON 字符串字面量拼进脚本:引号、反斜杠、换行都转义;U+2028/2029 在旧脚本里也算换行,一并转成转义。 */
    private fun q(s: String) = JsonPrimitive(s).toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    /**
     * 开始读:内容留在窗口变量里直到 [doneScript];超过上限、读不出来都记失败。
     * 存下 AbortController 与 FileReader,好让 [doneScript] 主动中止还没结束的读取。
     */
    internal fun startScript(store: String, token: String, url: String, maxBytes: Long) = """
        (function(){
          var n=${q(store)},u=${q(url)},t=${q(token)},max=$maxBytes;
          var s=window[n]={tok:t,done:false,err:null,b64:"",mime:"",len:-1,ctrl:null,fr:null};
          // 主动停掉还没结束的 fetch / FileReader(doneScript 或到点时调)
          s.abort=function(){
            try{if(s.ctrl)s.ctrl.abort()}catch(e){}
            try{if(s.fr&&s.fr.readyState===1)s.fr.abort()}catch(e){}
            s.ctrl=null;s.fr=null;
          };
          // App 没来取(超时、标签被丢下)时到点自己中止、丢掉
          window.setTimeout(function(){if(window[n]===s){s.abort();try{delete window[n]}catch(e){window[n]=null}}},120000);
          try {
            // blob: 只有页面自己读得到;不是 blob: 就交给调用方(data: 由 App 自己解)
            var c=s.ctrl=(typeof AbortController==="function")?new AbortController():null;
            fetch(u,c?{signal:c.signal}:undefined).then(function(r){
              var cl=Number(r.headers.get("content-length"));
              if(isFinite(cl)&&cl>max){s.err="too_large";s.done=true;return null;}
              return r.blob();
            }).then(function(b){
              if(!b)return;
              if(window[n]!==s||s.tok!==t)return;
              if(b.size>max){s.err="too_large";s.done=true;return;}
              var fr=s.fr=new FileReader();
              fr.onload=function(){
                s.fr=null;
                if(window[n]!==s||s.tok!==t)return;
                var x=String(fr.result);var i=x.indexOf(",");
                s.b64=i>=0?x.slice(i+1):"";s.mime=b.type||"";s.len=s.b64.length;s.done=true;
              };
              fr.onerror=function(){s.fr=null;if(window[n]===s&&s.tok===t){s.err="unreadable";s.done=true;}};
              fr.readAsDataURL(b);
            },function(){if(window[n]===s&&s.tok===t){s.err="unreadable";s.done=true;}});
          } catch (e) { s.err="unreadable"; s.done=true; }
          return true;
        })()
    """.trimIndent()

    /** P 还是等着,K<长度> 读好了,E<原因> 失败。 */
    internal fun pollScript(store: String, token: String) = """
        (function(){
          var s=window[${q(store)}];
          if(!s||s.tok!==${q(token)})return "Egone";
          if(!s.done)return "P";
          if(s.err)return "E"+s.err;
          return "K"+s.len;
        })()
    """.trimIndent()

    internal fun chunkScript(store: String, token: String, start: Int) = """
        (function(){
          var s=window[${q(store)}];
          if(!s||s.tok!==${q(token)}||!s.done||s.err)return null;
          return s.b64.slice($start,$start+${BlobChunks.CHUNK});
        })()
    """.trimIndent()

    internal fun mimeScript(store: String, token: String) = """
        (function(){
          var s=window[${q(store)}];
          if(!s||s.tok!==${q(token)})return null;
          return s.mime;
        })()
    """.trimIndent()

    internal fun doneScript(store: String, token: String) = """
        (function(){
          var n=${q(store)},s=window[n];
          if(s&&s.tok===${q(token)}){
            try{if(s.abort)s.abort()}catch(e){}
            s.tok="";s.b64="";
            try{delete window[n]}catch(e){window[n]=null}
          }
          return true;
        })()
    """.trimIndent()

    /** 页面上指向 [url] 的带 download 的链接的名字。 */
    internal fun nameScript(url: String) = """
        (function(){
          var u=${q(url)};
          var list=document.querySelectorAll('a[download]');
          var n=Math.min(list.length,$MAX_LINKS);
          for(var i=0;i<n;i++){
            if(String(list[i].href)===u){
              var d=list[i].getAttribute('download');
              if(d)return String(d);
            }
          }
          return null;
        })()
    """.trimIndent()
}
