package com.aiverse.feature.agent.domain.mcp

import com.aiverse.core.util.FileLogger
import com.aiverse.feature.agent.domain.mcp.auth.WwwAuthenticateParser
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 旧版 MCP「HTTP + SSE」传输（2024-11 版规范，server 端常见于 `.../sse`）。
 *
 * 与 [StreamableHttpTransport] 的区别在会话形态：这里要先 `GET` 一条 SSE 长连接，server 通过
 * `event: endpoint` 下发真正接收 JSON-RPC 的地址（通常带 `sessionId` 查询参数），之后所有请求
 * 都以 `POST` 发到该地址、应答则从 SSE 流里以 `event: message` 回来。只支持新版
 * [StreamableHttpTransport] 的 server 并不会响应这条 GET，反之亦然。
 *
 * SSE 解析沿用 [StreamableHttpTransport] 的手工读行方式，不引入 okhttp-sse：
 * 空 `data:` 是保活事件，必须跳过，否则会被当成空 JSON 解析失败。
 */
class HttpSseTransport(
    private val endpoint: String,
    private val client: OkHttpClient,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val authorizationProvider: (() -> String?)? = null,
    private val json: Json = DEFAULT_JSON,
    /** 单次请求与等待 SSE 建链的总超时（毫秒）；0 表示不限制。 */
    private val timeoutMs: Long = 0L
) : McpTransport {

    private companion object {
        const val TAG = "McpSseTransport"
        val JSON_MEDIA = "application/json".toMediaType()
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val idCounter = AtomicLong(0)

    /** 请求 id → 等待中的应答；SSE 流收到同 id 的 message 时完成。 */
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<String>>()

    /** server 下发的消息投递地址；建链前为 null。 */
    private val postEndpoint = CompletableDeferred<String>()

    @Volatile
    private var streamCall: Call? = null

    private var streamJob: Job? = null

    private val callClient: OkHttpClient =
        if (timeoutMs > 0) {
            client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        } else {
            client
        }

    override suspend fun request(method: String, params: JsonObject?): JsonRpcResponse =
        withContext(Dispatchers.IO) {
            val id = idCounter.incrementAndGet()
            val body = json.encodeToString(
                JsonRpcRequest.serializer(),
                JsonRpcRequest(id = id, method = method, params = params)
            )
            val waiter = CompletableDeferred<String>()
            pending[id] = waiter
            try {
                val raw = awaitEndpoint()
                post(raw, body, method)
                FileLogger.d(TAG, "→ [$method] id=$id 已投递，等 SSE 回包")
                val payload = if (timeoutMs > 0) {
                    withTimeoutOrNull(timeoutMs) { waiter.await() }
                        ?: throw McpException(message = "[$method] MCP 请求超时（${timeoutMs}ms）")
                } else {
                    waiter.await()
                }
                decodeResponse(payload, id, method)
            } catch (e: InterruptedIOException) {
                throw McpException(message = "[$method] MCP 请求超时（${timeoutMs}ms）", cause = e)
            } finally {
                pending.remove(id)
            }
        }

    override suspend fun notify(method: String, params: JsonObject?) = withContext(Dispatchers.IO) {
        val body = json.encodeToString(
            JsonRpcNotification.serializer(),
            JsonRpcNotification(method = method, params = params)
        )
        val raw = awaitEndpoint()
        post(raw, body, method)
    }

    override fun close() {
        pending.values.forEach { it.cancel() }
        pending.clear()
        runCatching { streamCall?.cancel() }
        streamCall = null
        scope.cancel()
    }

    /** 建链（幂等）并等到 `event: endpoint`；server 不下发就直接失败，避免请求悬空。 */
    private suspend fun awaitEndpoint(): String {
        if (!postEndpoint.isCompleted) {
            if (streamJob == null) {
                streamJob = scope.launch { openStream() }
            }
            val ready = if (timeoutMs > 0) {
                withTimeoutOrNull(timeoutMs) { postEndpoint.await() }
                    ?: throw McpException(message = "等待 MCP SSE 建链超时（${timeoutMs}ms）：$endpoint")
            } else {
                postEndpoint.await()
            }
            return ready
        }
        return postEndpoint.await()
    }

    /** 读 SSE 长连接：`event: endpoint` 记地址，`event: message` 按 id 派发给等待者。 */
    private fun openStream() {
        val request = Request.Builder().url(endpoint).headers(buildHeaders(acceptSse = true)).get().build()
        streamCall = callClient.newCall(request)
        try {
            streamCall?.execute()?.use { resp ->
                if (resp.code == 401) {
                    throw McpAuthRequiredException(WwwAuthenticateParser.parse(resp.header("WWW-Authenticate")))
                }
                if (!resp.isSuccessful) {
                    throw McpException(message = "MCP SSE 建链失败：HTTP ${resp.code} ${resp.message}")
                }
                val reader = resp.body?.charStream()?.buffered() ?: throw McpException(message = "MCP SSE 响应体为空")
                var event = ""
                val data = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.isBlank() -> {
                            dispatch(event, data.toString())
                            event = ""
                            data.setLength(0)
                        }
                        line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                        // 空 data 是保活（server 定期 ping），跳过即可，不要当负载处理。
                        line.startsWith("data:") -> {
                            val chunk = line.removePrefix("data:").trim()
                            if (chunk.isNotEmpty()) {
                                if (data.isNotEmpty()) data.append('\n')
                                data.append(chunk)
                            }
                        }
                    }
                }
                // 流正常结束：若有等待中的请求，通知它们失败，避免一直挂到超时。
                failPending("MCP SSE 连接已关闭")
            }
        } catch (e: McpAuthRequiredException) {
            failPending(e.message ?: "MCP 需要重新授权")
            throw e
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException || e is InterruptedException) throw e
            FileLogger.w(TAG, "MCP SSE 读流中断: $endpoint", e)
            failPending(e.message ?: "MCP SSE 连接中断")
        }
    }

    private fun dispatch(event: String, data: String) {
        if (data.isEmpty()) return
        when (event) {
            "endpoint" -> {
                // server 可能下发相对路径，按建链地址解析成绝对地址。
                val target = runCatching { endpoint.toHttpUrlOrNull()?.resolve(data)?.toString() }
                    .getOrNull()
                    ?: data
                if (!postEndpoint.isCompleted) postEndpoint.complete(target)
                FileLogger.d(TAG, "SSE 下发投递地址: $target")
            }
            "message", "" -> {
                val id = runCatching {
                    json.parseToJsonElement(data).let { el ->
                        (el as? JsonObject)?.get("id")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() }
                    }
                }.getOrNull() ?: return
                pending[id]?.complete(data)
            }
        }
    }

    private fun failPending(reason: String) {
        pending.values.forEach { it.completeExceptionally(McpException(message = reason)) }
        pending.clear()
    }

    private fun post(target: String, bodyJson: String, method: String) {
        try {
            callClient.newCall(
                Request.Builder()
                    .url(target)
                    .headers(buildHeaders(acceptSse = false))
                    .post(bodyJson.toRequestBody(JSON_MEDIA))
                    .build()
            ).execute().use { resp ->
                if (resp.code == 401) {
                    throw McpAuthRequiredException(WwwAuthenticateParser.parse(resp.header("WWW-Authenticate")))
                }
                // 旧版传输按规范回 202 且 body 为空；非 2xx 说明投递失败，直接报出来。
                if (!resp.isSuccessful) {
                    throw McpException(message = "HTTP ${resp.code} 投递 $method 失败: ${resp.message}")
                }
            }
        } catch (e: InterruptedIOException) {
            throw McpException(message = "[$method] MCP 请求超时（${timeoutMs}ms）", cause = e)
        }
    }

    private fun buildHeaders(acceptSse: Boolean): Headers {
        val builder = Headers.Builder()
        builder.add("Accept", if (acceptSse) "text/event-stream" else "application/json")
        if (!acceptSse) builder.add("Content-Type", "application/json")
        // 用户显式配了 Authorization 时优先，不覆盖。
        val hasExplicitAuth = extraHeaders.keys.any { it.equals("Authorization", ignoreCase = true) }
        if (!hasExplicitAuth) {
            authorizationProvider?.invoke()?.takeIf { it.isNotBlank() }?.let { builder.add("Authorization", "Bearer $it") }
        }
        extraHeaders.forEach { (k, v) -> builder.add(k, v) }
        return builder.build()
    }

    private fun decodeResponse(rawJson: String, expectedId: Long, method: String): JsonRpcResponse {
        val response = runCatching { json.decodeFromString(JsonRpcResponse.serializer(), rawJson) }
            .getOrElse { throw McpException(message = "$method 响应 JSON 解析失败: ${it.message}", cause = it) }
        if (response.id != expectedId) {
            throw McpException(message = "$method 响应 id 不匹配：期望 $expectedId，实际 ${response.id}")
        }
        return response
    }
}
