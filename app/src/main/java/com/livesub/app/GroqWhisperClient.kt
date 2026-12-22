package com.livesub.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

data class TranscriptionResult(
    val text: String,
    val detectedLanguage: String
)

class GroqRateLimitException(
    val retryAfterSeconds: Long,
    message: String
) : IllegalStateException(message)

class GroqWhisperClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun transcribe(
        pcmSamples: ShortArray,
        sampleRate: Int,
        apiKey: String,
        sourceLangCode: String,
        model: String = MODEL_TURBO
    ): TranscriptionResult = withContext(Dispatchers.IO) {
        val wavBytes = encodePcm16ToWav(pcmSamples, sampleRate)
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "chunk.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType())
            )
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")

        if (sourceLangCode != "auto") {
            bodyBuilder.addFormDataPart("language", sourceLangCode)
        }

        val request = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .post(bodyBuilder.build())
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val apiMsg = try {
                    JSONObject(raw).optJSONObject("error")?.optString("message", "").orEmpty().trim()
                } catch (_: Exception) {
                    ""
                }
                if (response.code == 429) {
                    val headerSec = response.header("Retry-After")?.trim()?.toDoubleOrNull()?.toLong()
                    val msgSec = Regex("""try again in\s+(\d+(?:\.\d+)?)s""", RegexOption.IGNORE_CASE)
                        .find(apiMsg)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toLong()
                    val retrySec = (headerSec ?: msgSec ?: 12L).coerceIn(5L, 120L)
                    throw GroqRateLimitException(retrySec, "Groq 429 (chờ ${retrySec}s)")
                }
                val suffix = if (apiMsg.isNotEmpty()) ": $apiMsg" else ""
                throw IllegalStateException("Groq API lỗi HTTP ${response.code}$suffix")
            }
            val json = JSONObject(raw)
            val text = json.optString("text", "").trim()
            val detectedRaw = json.optString("language", sourceLangCode)
            val detectedCode = LangCatalog.normalizeCode(detectedRaw)
            TranscriptionResult(text = text, detectedLanguage = detectedCode)
        }
    }

    private fun encodePcm16ToWav(samples: ShortArray, sampleRate: Int): ByteArray {
        val numChannels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * numChannels * bitsPerSample / 8
        val dataSize = samples.size * 2
        val totalSize = 44 + dataSize

        val buffer = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        // RIFF header
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        // fmt chunk
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1.toShort()) // PCM
        buffer.putShort(numChannels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort((numChannels * bitsPerSample / 8).toShort())
        buffer.putShort(bitsPerSample.toShort())
        // data chunk
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        for (sample in samples) {
            buffer.putShort(sample)
        }
        return buffer.array()
    }

    companion object {
        const val MODEL_TURBO = "whisper-large-v3-turbo"
        const val MODEL_STANDARD = "whisper-large-v3"
    }
}
