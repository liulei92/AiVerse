package com.aiverse.feature.agent.domain.provider

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Responses API 的 WebSocket 长连接。
 *
 * 与服务端建连后由调用方发送 `response.create` 事件，服务端逐条回推与 SSE 同构的语义事件。
 * 这里只做通道层：把文本帧放进队列，由调用方按自己的空闲超时拉取。
 */
internal class ResponsesWebSocketConnection(
    client: OkHttpClient,
    url: String,
    headers: Map<String, String>
) {
    private sealed interface Frame {
        data class Text(val raw: String) : Frame
        data class Failure(val error: Throwable) : Frame
        data object Closed : Frame
    }

    private val frames = LinkedBlockingQueue<Frame>()
    private val opened = LinkedBlockingQueue<Boolean>(1)
    private val socket: WebSocket

    init {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> addHeader(name, value) } }
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.offer(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                frames.offer(Frame.Text(text))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                opened.offer(false)
                frames.offer(Frame.Failure(t))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                frames.offer(Frame.Closed)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                frames.offer(Frame.Closed)
            }
        })
    }

    /** 等待握手完成；超时返回 false。 */
    fun awaitOpen(timeoutMs: Long): Boolean =
        opened.poll(timeoutMs, TimeUnit.MILLISECONDS) == true

    fun send(text: String): Boolean = socket.send(text)

    /**
     * 取下一条事件原文。超时返回 null；连接异常或被对端关闭时抛 [IOException]。
     */
    fun nextText(timeoutMs: Long): String? = when (
        val frame = frames.poll(timeoutMs, TimeUnit.MILLISECONDS)
    ) {
        null -> null
        is Frame.Text -> frame.raw
        is Frame.Failure -> throw IOException("Responses WebSocket 异常断开", frame.error)
        Frame.Closed -> throw IOException("Responses WebSocket 已被对端关闭")
    }

    fun close() {
        runCatching { socket.close(NORMAL_CLOSURE, null) }
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
    }
}
