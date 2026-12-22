package com.livesub.app

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DeepgramRealtimeClient(
    private val apiKey: String,
    private val sourceLangCode: String,
    private val sampleRate: Int,
    private val onConnected: () -> Unit,
    private val onTranscript: (text: String, isFinal: Boolean, speechFinal: Boolean, detectedLang: String?) -> Unit,
    private val onError: (message: String, fatal: Boolean) -> Unit,
    private val onClosed: (reason: String) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val isConnected = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)
    private var webSocket: WebSocket? = null

    fun connect() {
        closing.set(false)
        isConnected.set(false)

        val baseUrl = "wss://api.deepgram.com/v1/listen" +
            "?encoding=linear16" +
            "&sample_rate=$sampleRate" +
            "&channels=1" +
            "&interim_results=true" +
            "&punctuate=true" +
            "&smart_format=true" +
            "&endpointing=900"

        val url = if (sourceLangCode == "auto") {
            "$baseUrl&model=nova-3&language=multi"
        } else {
            val dgLang = when (sourceLangCode) {
                "en" -> "en"
                "zh" -> "zh"
                "ja" -> "ja"
                "ko" -> "ko"
                "ru" -> "ru"
                "vi" -> "vi"
                else -> "en"
            }
            "$baseUrl&model=nova-2&language=$dgLang"
        }

        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Token ${apiKey.trim()}")
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isConnected.set(true)
                onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    if (json.optString("type") != "Results") return

                    val isFinal = json.optBoolean("is_final", false)
                    val speechFinal = json.optBoolean("speech_final", false)
                    val channel = json.optJSONObject("channel") ?: return
                    val alternatives = channel.optJSONArray("alternatives") ?: return
                    if (alternatives.length() == 0) return

                    val alt0 = alternatives.optJSONObject(0) ?: return
                    val transcript = alt0.optString("transcript", "").trim()
                    if (transcript.isEmpty()) return

                    val detectedRaw = alt0.optJSONArray("languages")
                        ?.takeIf { it.length() > 0 }
                        ?.optString(0)
                        ?.takeIf { it.isNotBlank() }
                        ?: channel.optString("detected_language", "").takeIf { it.isNotBlank() }
                    val detectedLang = detectedRaw?.let { LangCatalog.normalizeCode(it) }

                    onTranscript(transcript, isFinal, speechFinal, detectedLang)
                } catch (_: Exception) {
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                isConnected.set(false)
                if (!closing.get()) {
                    onClosed(reason.ifBlank { "HTTP/WS $code" })
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected.set(false)
                if (!closing.get()) {
                    onClosed(reason.ifBlank { "HTTP/WS $code" })
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnected.set(false)
                if (closing.get()) return

                val code = response?.code
                when (code) {
                    401, 403 -> onError("Sai Deepgram API Key (HTTP $code)", true)
                    402 -> onError("Tài khoản Deepgram hết credit (HTTP 402)", true)
                    else -> onError(
                        "Mất kết nối Deepgram: ${t.message ?: "HTTP ${code ?: "?"}"}",
                        false
                    )
                }
            }
        })
    }

    fun sendPcm(samples: ShortArray, count: Int): Boolean {
        val ws = webSocket ?: return false
        if (!isConnected.get() || closing.get() || count <= 0) return false

        val buffer = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            buffer.putShort(samples[i])
        }
        return ws.send(buffer.array().toByteString())
    }

    fun sendKeepAlive() {
        val ws = webSocket ?: return
        if (!isConnected.get() || closing.get()) return
        ws.send("""{"type":"KeepAlive"}""")
    }

    fun close() {
        closing.set(true)
        isConnected.set(false)
        try {
            webSocket?.send("""{"type":"CloseStream"}""")
        } catch (_: Exception) {
        }
        try {
            webSocket?.close(1000, "stopped")
        } catch (_: Exception) {
        }
        webSocket = null
    }
}
