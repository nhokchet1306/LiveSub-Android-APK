package com.livesub.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class AudioCaptureService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null

    private lateinit var prefs: Prefs
    private lateinit var overlay: CaptionOverlayManager
    private val translator = TranslatorEngine()
    private val groqClient = GroqWhisperClient()
    private var deepgramClient: DeepgramRealtimeClient? = null

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var voskModel: Model? = null
    private var voskRecognizer: Recognizer? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopCaptureAndSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        overlay = CaptionOverlayManager(this, prefs) {
            stopCaptureAndSelf()
        }
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureAndSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_APPEARANCE -> {
                overlay.applyAppearance()
                return START_STICKY
            }
            ACTION_START -> {
                val useInternal = prefs.audioSource == Prefs.AUDIO_INTERNAL
                startForegroundWithType(useInternal)

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val projectionData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }

                startCapture(useInternal, resultCode, projectionData)
            }
        }
        return START_STICKY
    }

    private fun startForegroundWithType(useInternal: Boolean) {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (useInternal) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIF_ID, notification, fgsType)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startCapture(useInternal: Boolean, resultCode: Int, projectionData: Intent?) {
        stopResourcesOnly()
        overlay.show()
        overlay.updateStatus("", isError = false)
        setRunningState(true)
        if (prefs.autoHideWhenSilent) {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    this,
                    "LiveSub đang chạy — mở video để hiện phụ đề",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        captureJob = serviceScope.launch {
            try {
                val recorder = if (useInternal) {
                    if (resultCode != Activity.RESULT_OK || projectionData == null) {
                        throw IllegalStateException("Chưa có quyền thu âm thanh nội bộ.")
                    }
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val mp = mpm.getMediaProjection(resultCode, projectionData)
                        ?: throw IllegalStateException("Không tạo được phiên ghi âm hệ thống.")
                    mp.registerCallback(projectionCallback, null)
                    mediaProjection = mp

                    val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mp)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build()

                    val minBuf = AudioRecord.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(SAMPLE_RATE)

                    AudioRecord.Builder()
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(SAMPLE_RATE)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(minBuf * 2)
                        .setAudioPlaybackCaptureConfig(captureConfig)
                        .build()
                } else {
                    val minBuf = AudioRecord.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(SAMPLE_RATE)
                    AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                }

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Không khởi tạo được bộ thu âm thanh.")
                }

                audioRecord = recorder
                recorder.startRecording()

                when {
                    prefs.asrEngine == Prefs.ENGINE_DEEPGRAM && prefs.deepgramApiKey.isNotBlank() -> {
                        runDeepgramRealtimeLoop(recorder)
                    }
                    prefs.asrEngine == Prefs.ENGINE_CLOUD && prefs.groqApiKey.isNotBlank() -> {
                        runCloudGroqLoop(recorder)
                    }
                    else -> {
                        runOfflineVoskLoop(recorder)
                    }
                }
            } catch (e: Throwable) {
                overlay.updateStatus("Lỗi: ${e.message ?: e::class.java.simpleName}", isError = true)
                overlay.updateCaption("", "Không thể chạy: ${e.message ?: "Vui lòng kiểm tra quyền & cấu hình."}", isLiveCaption = false)
            }
        }
    }

    private suspend fun runOfflineVoskLoop(recorder: AudioRecord) = coroutineScope {
        val sourceLang = if (prefs.sourceLang == "auto") "en" else prefs.sourceLang
        val targetLang = prefs.targetLang
        val modelDir = VoskModelManager.findModelDir(this@AudioCaptureService, sourceLang)
            ?: throw IllegalStateException("Chưa tải model Offline cho '$sourceLang'. Hãy quay lại app để tải.")

        overlay.updateStatus("", isError = false)
        overlay.updateCaption("", "Đang nạp model Offline...", isLiveCaption = false)

        val model = Model(modelDir.absolutePath)
        val recognizer = Recognizer(model, SAMPLE_RATE.toFloat())
        voskModel = model
        voskRecognizer = recognizer

        overlay.updateCaption("", "Sẵn sàng — phát video để xem phụ đề!", isLiveCaption = false)

        launch {
            translator.ensureModelReady(sourceLang, targetLang) {
                overlay.updateCaption("", "Đang tải gói dịch...", isLiveCaption = false)
            }
            overlay.updateStatus("", isError = false)
        }

        val translationQueue = Channel<Pair<String, Boolean>>(Channel.CONFLATED)
        launch {
            for ((text, _) in translationQueue) {
                val translated = translator.translate(text, sourceLang, targetLang)
                overlay.updateCaption(text, translated)
            }
        }

        val buf = ShortArray(2048)
        var lastPartial = ""
        var lastPartialMs = 0L
        var committedSentence = ""
        var sentenceEnded = false
        var lastActivityMs = 0L
        val useInternal = prefs.audioSource == Prefs.AUDIO_INTERNAL
        var heardAudioYet = false
        var zeroAudioFrames = 0

        try {
            while (isActive) {
                val read = recorder.read(buf, 0, buf.size)
                if (read <= 0) continue

                val rms = computeRms(buf, read)
                if (useInternal && !heardAudioYet) {
                    if (rms < 5.0) {
                        zeroAudioFrames += 1
                        if (zeroAudioFrames == 65) {
                            overlay.updateStatus(
                                "Chưa thu được tiếng video — thử tăng âm lượng hoặc đổi sang Micro dự phòng",
                                isError = true
                            )
                        }
                    } else if (rms >= 20.0) {
                        heardAudioYet = true
                        overlay.updateStatus("", isError = false)
                    }
                }

                val processed = if (rms >= 20.0 && rms < 1400.0) boostQuietAudio(buf, read, rms) else buf
                val isFinal = recognizer.acceptWaveForm(processed, processed.size.coerceAtMost(read))
                val profile = currentSpeedProfile()
                if (isFinal) {
                    val text = extractVoskText(recognizer.result, "text")
                    if (text.isNotEmpty()) {
                        val now = System.currentTimeMillis()
                        if (sentenceEnded || (lastActivityMs > 0L && now - lastActivityMs >= profile.pauseResetMs)) {
                            committedSentence = ""
                            sentenceEnded = false
                        }
                        lastActivityMs = now
                        committedSentence = trimToSlidingWindow(
                            joinSpeechParts(committedSentence, text, sourceLang),
                            profile.maxWindowChars,
                            sourceLang
                        )
                        val fullText = committedSentence
                        if (endsWithSentencePunctuation(fullText) && fullText.length >= profile.minEndChars) {
                            sentenceEnded = true
                        }
                        lastPartial = ""
                        if (!translator.isModelReady(sourceLang, targetLang)) {
                            overlay.updateCaption(fullText, fullText)
                        }
                        translationQueue.trySend(fullText to true)
                    }
                } else {
                    val now = System.currentTimeMillis()
                    val partial = extractVoskText(recognizer.partialResult, "partial")
                    if (partial.isNotEmpty() && partial != lastPartial && (now - lastPartialMs >= profile.interimMs)) {
                        if (sentenceEnded || (lastActivityMs > 0L && now - lastActivityMs >= profile.pauseResetMs)) {
                            committedSentence = ""
                            sentenceEnded = false
                        }
                        lastActivityMs = now
                        val combined = trimToSlidingWindow(
                            joinSpeechParts(committedSentence, partial, sourceLang),
                            profile.maxWindowChars,
                            sourceLang
                        )
                        if (combined.length >= 2) {
                            lastPartial = partial
                            lastPartialMs = now
                            if (!translator.isModelReady(sourceLang, targetLang)) {
                                overlay.updateCaption(combined, combined)
                            }
                            translationQueue.trySend(combined to false)
                        }
                    }
                }
            }
        } finally {
            translationQueue.close()
        }
    }

    private suspend fun runDeepgramRealtimeLoop(recorder: AudioRecord) = coroutineScope {
        val apiKey = prefs.deepgramApiKey
        val sourceLang = prefs.sourceLang
        val targetLang = prefs.targetLang
        overlay.updateStatus("", isError = false)
        overlay.updateCaption("", "Sẵn sàng — đang kết nối Deepgram Realtime...", isLiveCaption = false)

        if (sourceLang != "auto") {
            launch {
                translator.ensureModelReady(sourceLang, targetLang) {
                    overlay.updateCaption("", "Đang tải gói dịch...", isLiveCaption = false)
                }
                overlay.updateStatus("", isError = false)
            }
        }

        val translationQueue = Channel<Triple<String, String, String>>(Channel.CONFLATED)
        launch {
            for ((text, srcForTranslate, tgt) in translationQueue) {
                val translated = translator.translate(text, srcForTranslate, tgt)
                overlay.updateCaption(text, translated)
            }
        }

        val sentenceLock = Any()
        var committedSentence = ""
        var sentenceEnded = false
        var lastTranscriptMs = 0L
        var lastInterimMs = 0L
        val fatalError = AtomicBoolean(false)
        val needsReconnect = AtomicBoolean(false)

        fun openClient() {
            try {
                deepgramClient?.close()
            } catch (_: Exception) {}

            val client = DeepgramRealtimeClient(
                apiKey = apiKey,
                sourceLangCode = sourceLang,
                sampleRate = SAMPLE_RATE,
                onConnected = {
                    overlay.updateStatus("", isError = false)
                    overlay.updateCaption("", "Sẵn sàng — phát video để nghe & dịch realtime!", isLiveCaption = false)
                },
                onTranscript = { text, isFinal, speechFinal, detectedLang ->
                    synchronized(sentenceLock) {
                        val now = System.currentTimeMillis()
                        val profile = currentSpeedProfile()
                        val srcForTranslate = if (sourceLang == "auto") {
                            detectedLang ?: "en"
                        } else {
                            sourceLang
                        }
                        if (sentenceEnded ||
                            (lastTranscriptMs > 0L && now - lastTranscriptMs >= profile.pauseResetMs)
                        ) {
                            committedSentence = ""
                            sentenceEnded = false
                        }
                        lastTranscriptMs = now

                        if (isFinal || speechFinal) {
                            committedSentence = trimToSlidingWindow(
                                joinSpeechParts(committedSentence, text, srcForTranslate),
                                profile.maxWindowChars,
                                srcForTranslate
                            )
                            val fullText = committedSentence
                            val hasPunct = endsWithSentencePunctuation(fullText)
                            if ((speechFinal && (hasPunct || fullText.length >= profile.minEndChars)) ||
                                (hasPunct && fullText.length >= profile.minEndChars)
                            ) {
                                sentenceEnded = true
                            }
                            if (!translator.isModelReady(srcForTranslate, targetLang)) {
                                overlay.updateCaption(fullText, fullText)
                            }
                            translationQueue.trySend(Triple(fullText, srcForTranslate, targetLang))
                        } else if (now - lastInterimMs >= profile.interimMs && (committedSentence.isNotEmpty() || text.length >= 2)) {
                            lastInterimMs = now
                            val combined = trimToSlidingWindow(
                                joinSpeechParts(committedSentence, text, srcForTranslate),
                                profile.maxWindowChars,
                                srcForTranslate
                            )
                            if (!translator.isModelReady(srcForTranslate, targetLang)) {
                                overlay.updateCaption(combined, combined)
                            }
                            translationQueue.trySend(Triple(combined, srcForTranslate, targetLang))
                        }
                    }
                },
                onError = { message, fatal ->
                    overlay.updateStatus(message, isError = true)
                    if (fatal) {
                        fatalError.set(true)
                        overlay.updateCaption("", message, isLiveCaption = false)
                    } else {
                        needsReconnect.set(true)
                    }
                },
                onClosed = { reason ->
                    if (!fatalError.get()) {
                        overlay.updateStatus("Deepgram đóng kết nối ($reason) — đang nối lại...", isError = true)
                        needsReconnect.set(true)
                    }
                }
            )
            deepgramClient = client
            client.connect()
        }

        openClient()

        val frameBuf = ShortArray(1600) // 100ms at 16kHz
        val useInternal = prefs.audioSource == Prefs.AUDIO_INTERNAL
        val rmsThreshold = if (useInternal) 35.0 else 150.0
        var heardAudioYet = false
        var zeroAudioFrames = 0
        var silentFrames = 0
        var keepAliveCounter = 0

        try {
            while (isActive && !fatalError.get()) {
                val read = recorder.read(frameBuf, 0, frameBuf.size)
                if (needsReconnect.compareAndSet(true, false)) {
                    overlay.updateStatus("Deepgram mất kết nối — đang nối lại...", isError = true)
                    delay(2500L)
                    if (!isActive || fatalError.get()) break
                    openClient()
                }
                if (read <= 0) continue

                val rms = computeRms(frameBuf, read)
                if (useInternal && !heardAudioYet) {
                    if (rms < 5.0) {
                        zeroAudioFrames += 1
                        if (zeroAudioFrames == 80) {
                            overlay.updateStatus(
                                "Chưa thu được tiếng video — thử tăng âm lượng hoặc đổi sang Micro dự phòng",
                                isError = true
                            )
                        }
                    }
                }

                if (rms >= rmsThreshold) {
                    if (!heardAudioYet) {
                        heardAudioYet = true
                        overlay.updateStatus("", isError = false)
                    }
                    silentFrames = 0
                    keepAliveCounter = 0
                    val boosted = boostQuietAudio(frameBuf, read, rms)
                    deepgramClient?.sendPcm(boosted, boosted.size)
                } else {
                    silentFrames += 1
                    if (silentFrames <= 12) {
                        // Send ~1.2s trailing silence so Deepgram finalizes the utterance
                        deepgramClient?.sendPcm(frameBuf, read)
                    } else {
                        keepAliveCounter += 1
                        if (keepAliveCounter >= 50) {
                            keepAliveCounter = 0
                            deepgramClient?.sendKeepAlive()
                        }
                    }
                }
            }
        } finally {
            translationQueue.close()
            try {
                deepgramClient?.close()
            } catch (_: Exception) {}
            deepgramClient = null
        }
    }

    private suspend fun runCloudGroqLoop(recorder: AudioRecord) = coroutineScope {
        val apiKey = prefs.groqApiKey
        val sourceLang = prefs.sourceLang
        val targetLang = prefs.targetLang
        overlay.updateStatus("", isError = false)
        overlay.updateCaption("", "Sẵn sàng — phát video để nghe & dịch!", isLiveCaption = false)

        if (sourceLang != "auto") {
            launch {
                translator.ensureModelReady(sourceLang, targetLang) {
                    overlay.updateCaption("", "Đang tải gói dịch...", isLiveCaption = false)
                }
                overlay.updateStatus("", isError = false)
            }
        }

        val chunkQueue = Channel<ShortArray>(Channel.CONFLATED)

        launch {
            val cooldownUntil = mutableMapOf(
                GroqWhisperClient.MODEL_TURBO to 0L,
                GroqWhisperClient.MODEL_STANDARD to 0L
            )
            var lastReqAtMs = 0L
            val minRequestIntervalMs = 3500L

            fun pickAvailableModel(now: Long): String? {
                if ((cooldownUntil[GroqWhisperClient.MODEL_TURBO] ?: 0L) <= now) {
                    return GroqWhisperClient.MODEL_TURBO
                }
                if ((cooldownUntil[GroqWhisperClient.MODEL_STANDARD] ?: 0L) <= now) {
                    return GroqWhisperClient.MODEL_STANDARD
                }
                return null
            }

            fun alternateModel(current: String): String {
                return if (current == GroqWhisperClient.MODEL_TURBO) {
                    GroqWhisperClient.MODEL_STANDARD
                } else {
                    GroqWhisperClient.MODEL_TURBO
                }
            }

            suspend fun sendWithFallback(pcm: ShortArray, model: String): TranscriptionResult {
                return try {
                    groqClient.transcribe(pcm, SAMPLE_RATE, apiKey, sourceLang, model)
                } catch (e: GroqRateLimitException) {
                    val nowErr = System.currentTimeMillis()
                    cooldownUntil[model] = nowErr + e.retryAfterSeconds * 1000L
                    val alt = alternateModel(model)
                    if ((cooldownUntil[alt] ?: 0L) <= nowErr) {
                        overlay.updateStatus("Đang chuyển model dự phòng...", isError = true)
                        try {
                            groqClient.transcribe(pcm, SAMPLE_RATE, apiKey, sourceLang, alt)
                        } catch (e2: GroqRateLimitException) {
                            cooldownUntil[alt] = System.currentTimeMillis() + e2.retryAfterSeconds * 1000L
                            throw e2
                        }
                    } else {
                        throw e
                    }
                }
            }

            for (pcmToSend in chunkQueue) {
                if (!isActive) break

                var now = System.currentTimeMillis()
                var model = pickAvailableModel(now)
                if (model == null) {
                    val nextAvailable = cooldownUntil.values.minOrNull() ?: now
                    val waitMs = (nextAvailable - now).coerceAtLeast(1000L)
                    val waitSec = ((waitMs + 999L) / 1000L).coerceAtLeast(1L)
                    overlay.updateStatus("Groq tạm nghỉ ${waitSec}s (tránh 429)...", isError = true)
                    delay(waitMs)
                    if (!isActive) break
                    now = System.currentTimeMillis()
                    model = pickAvailableModel(now) ?: GroqWhisperClient.MODEL_TURBO
                }

                val sinceLast = now - lastReqAtMs
                if (lastReqAtMs > 0L && sinceLast < minRequestIntervalMs) {
                    delay(minRequestIntervalMs - sinceLast)
                    if (!isActive) break
                }

                lastReqAtMs = System.currentTimeMillis()
                try {
                    val boostedPcm = boostQuietAudio(pcmToSend, pcmToSend.size, computeRms(pcmToSend, pcmToSend.size))
                    val res = sendWithFallback(boostedPcm, model)
                    overlay.updateStatus("", isError = false)
                    val text = res.text.trim()
                    if (text.isNotEmpty() && !isBlankHallucination(text)) {
                        val srcForTranslate = if (sourceLang == "auto") res.detectedLanguage else sourceLang
                        if (!translator.isModelReady(srcForTranslate, targetLang)) {
                            overlay.updateCaption(text, text)
                        }
                        val translated = translator.translate(text, srcForTranslate, targetLang)
                        overlay.updateCaption(text, translated)
                    }
                } catch (e: GroqRateLimitException) {
                    overlay.updateStatus("Groq 429 — tự thử lại sau ${e.retryAfterSeconds}s...", isError = true)
                } catch (e: Exception) {
                    overlay.updateStatus("Cloud lỗi: ${e.message ?: "Kiểm tra mạng/API key"}", isError = true)
                }
            }
        }

        val frameSize = 1600 // 100ms at 16kHz
        val frameBuf = ShortArray(frameSize)
        val chunkSamples = ArrayList<Short>(SAMPLE_RATE * 4)

        val useInternal = prefs.audioSource == Prefs.AUDIO_INTERNAL
        var speaking = false
        var silenceFrames = 0
        var heardAudioYet = false
        var zeroAudioFrames = 0
        val rmsThreshold = if (useInternal) 45.0 else 200.0
        var currentFrames = 0

        try {
            while (isActive) {
                val read = recorder.read(frameBuf, 0, frameBuf.size)
                if (read <= 0) continue

                val (minSamples, maxFrames, endSilenceFrames) = when (prefs.captionSpeed) {
                    Prefs.SPEED_FAST -> Triple((SAMPLE_RATE * 1.0).toInt(), 30, 6)
                    Prefs.SPEED_FULL -> Triple((SAMPLE_RATE * 2.0).toInt(), 55, 10)
                    else -> Triple((SAMPLE_RATE * 1.4).toInt(), 40, 7)
                }

                val rms = computeRms(frameBuf, read)
                if (useInternal && !heardAudioYet && rms < 5.0) {
                    zeroAudioFrames += 1
                    if (zeroAudioFrames == 80) {
                        overlay.updateStatus(
                            "Chưa thu được tiếng video — thử tăng âm lượng hoặc đổi sang Micro dự phòng",
                            isError = true
                        )
                    }
                }

                if (rms >= rmsThreshold) {
                    if (!heardAudioYet) {
                        heardAudioYet = true
                        overlay.updateStatus("", isError = false)
                    }
                    speaking = true
                    silenceFrames = 0
                } else if (speaking) {
                    silenceFrames += 1
                }

                if (speaking) {
                    for (i in 0 until read) {
                        chunkSamples.add(frameBuf[i])
                    }
                    currentFrames += 1

                    val shouldFlush = (silenceFrames >= endSilenceFrames && chunkSamples.size >= minSamples) ||
                        currentFrames >= maxFrames
                    if (shouldFlush) {
                        val pcmToSend = chunkSamples.toShortArray()
                        chunkSamples.clear()
                        speaking = false
                        silenceFrames = 0
                        currentFrames = 0
                        chunkQueue.trySend(pcmToSend)
                    }
                }
            }
        } finally {
            chunkQueue.close()
        }
    }

    private fun extractVoskText(jsonStr: String?, key: String): String {
        if (jsonStr.isNullOrBlank()) return ""
        return try {
            JSONObject(jsonStr).optString(key, "").trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun computeRms(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / count)
    }

    private fun boostQuietAudio(samples: ShortArray, count: Int, rms: Double): ShortArray {
        if (count <= 0) return ShortArray(0)
        if (rms < 20.0 || rms >= 1400.0) return samples.copyOf(count)
        val gain = (2400.0 / rms).coerceIn(1.0, 8.0)
        val out = ShortArray(count)
        for (i in 0 until count) {
            val boosted = (samples[i] * gain).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = boosted.toShort()
        }
        return out
    }

    private data class SpeedProfile(
        val interimMs: Long,
        val maxWindowChars: Int,
        val pauseResetMs: Long,
        val minEndChars: Int
    )

    private fun currentSpeedProfile(): SpeedProfile {
        return when (prefs.captionSpeed) {
            Prefs.SPEED_FAST -> SpeedProfile(
                interimMs = 180L,
                maxWindowChars = 52,
                pauseResetMs = 800L,
                minEndChars = 14
            )
            Prefs.SPEED_FULL -> SpeedProfile(
                interimMs = 450L,
                maxWindowChars = 120,
                pauseResetMs = 1600L,
                minEndChars = 35
            )
            else -> SpeedProfile(
                interimMs = 250L,
                maxWindowChars = 76,
                pauseResetMs = 1000L,
                minEndChars = 20
            )
        }
    }

    private fun trimToSlidingWindow(text: String, maxChars: Int, langCode: String): String {
        val clean = text.trim()
        if (clean.length <= maxChars) return clean

        val tail = clean.substring(clean.length - maxChars)
        val halfLen = maxChars / 2

        // Prefer trimming cleanly right after a sentence/clause break in the first half
        var breakIdx = -1
        for (i in 0 until halfLen.coerceAtMost(tail.length)) {
            val c = tail[i]
            if (c == '.' || c == '!' || c == '?' || c == '。' || c == '！' || c == '？' ||
                c == ',' || c == '，' || c == ';' || c == '；'
            ) {
                breakIdx = i + 1
            }
        }
        if (breakIdx > 0 && tail.length - breakIdx >= maxChars / 3) {
            return tail.substring(breakIdx).trim()
        }

        // For spaced languages, avoid starting mid-word
        if (langCode != "zh" && langCode != "ja") {
            val spaceIdx = tail.indexOf(' ')
            if (spaceIdx in 1 until halfLen) {
                return tail.substring(spaceIdx + 1).trim()
            }
        }

        return tail.trim()
    }

    private fun joinSpeechParts(existing: String, addition: String, langCode: String): String {
        val left = existing.trim()
        val right = addition.trim()
        if (left.isEmpty()) return right
        if (right.isEmpty()) return left
        val sep = if (langCode == "zh" || langCode == "ja") "" else " "
        return "$left$sep$right"
    }

    private fun endsWithSentencePunctuation(text: String): Boolean {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return false
        val last = trimmed.last()
        return last == '.' || last == '!' || last == '?' || last == '。' || last == '！' || last == '？'
    }

    private fun isBlankHallucination(text: String): Boolean {
        val lower = text.lowercase().trim()
        return lower == "." || lower == "..." || lower == "you" || lower == "thank you." || lower == "thanks for watching!"
    }

    private fun stopResourcesOnly() {
        captureJob?.cancel()
        captureJob = null

        try {
            deepgramClient?.close()
        } catch (_: Exception) {}
        deepgramClient = null

        try {
            audioRecord?.stop()
        } catch (_: Exception) {}
        try {
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null

        try {
            voskRecognizer?.close()
        } catch (_: Exception) {}
        voskRecognizer = null

        try {
            voskModel?.close()
        } catch (_: Exception) {}
        voskModel = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {}
        mediaProjection = null
    }

    private fun stopCaptureAndSelf() {
        stopResourcesOnly()
        overlay.dismiss()
        setRunningState(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun setRunningState(running: Boolean) {
        isRunning = running
        val b = Intent(ACTION_STATE_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_RUNNING, running)
        }
        sendBroadcast(b)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AudioCaptureService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_subtitles)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, getString(R.string.action_stop), stopIntent)
            .build()
    }

    override fun onDestroy() {
        stopResourcesOnly()
        overlay.dismiss()
        translator.close()
        serviceScope.cancel()
        setRunningState(false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.livesub.app.ACTION_START"
        const val ACTION_STOP = "com.livesub.app.ACTION_STOP"
        const val ACTION_UPDATE_APPEARANCE = "com.livesub.app.ACTION_UPDATE_APPEARANCE"
        const val ACTION_STATE_CHANGED = "com.livesub.app.ACTION_STATE_CHANGED"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        const val EXTRA_RUNNING = "running"

        private const val CHANNEL_ID = "livesub_capture_channel"
        private const val NOTIF_ID = 1001
        private const val SAMPLE_RATE = 16000

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
