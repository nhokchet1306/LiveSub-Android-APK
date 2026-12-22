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
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import kotlin.math.sqrt

class AudioCaptureService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null

    private lateinit var prefs: Prefs
    private lateinit var overlay: CaptionOverlayManager
    private val translator = TranslatorEngine()
    private val groqClient = GroqWhisperClient()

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
        overlay.updateStatus("LiveSub · Đang khởi động...")
        setRunningState(true)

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

                if (prefs.asrEngine == Prefs.ENGINE_CLOUD && prefs.groqApiKey.isNotBlank()) {
                    runCloudGroqLoop(recorder)
                } else {
                    runOfflineVoskLoop(recorder)
                }
            } catch (e: Exception) {
                overlay.updateStatus("Lỗi: ${e.message ?: "Không xác định"}")
                overlay.updateCaption("", "Không thể chạy: ${e.message ?: "Vui lòng kiểm tra quyền & cấu hình."}")
            }
        }
    }

    private suspend fun runOfflineVoskLoop(recorder: AudioRecord) {
        val sourceLang = if (prefs.sourceLang == "auto") "en" else prefs.sourceLang
        val targetLang = prefs.targetLang
        val modelDir = VoskModelManager.findModelDir(this, sourceLang)
            ?: throw IllegalStateException("Chưa tải model Offline cho '$sourceLang'. Hãy quay lại app để tải.")

        overlay.updateStatus("Offline ($sourceLang → $targetLang)")
        overlay.updateCaption("", "Đang nạp model Offline...")

        val model = Model(modelDir.absolutePath)
        val recognizer = Recognizer(model, SAMPLE_RATE.toFloat())
        voskModel = model
        voskRecognizer = recognizer

        overlay.updateCaption("", "Sẵn sàng — phát video để xem phụ đề!")

        val buf = ShortArray(2048)
        var lastPartial = ""
        var lastTranslateMs = 0L

        while (serviceScope.isActive) {
            val read = recorder.read(buf, 0, buf.size)
            if (read <= 0) continue

            val isFinal = recognizer.acceptWaveForm(buf, read)
            if (isFinal) {
                val text = extractVoskText(recognizer.result, "text")
                if (text.isNotEmpty()) {
                    lastPartial = ""
                    val translated = translator.translate(text, sourceLang, targetLang)
                    overlay.updateCaption(text, translated)
                }
            } else {
                val now = System.currentTimeMillis()
                val partial = extractVoskText(recognizer.partialResult, "partial")
                if (partial.isNotEmpty() && partial != lastPartial && (now - lastTranslateMs >= 350L)) {
                    lastPartial = partial
                    lastTranslateMs = now
                    val translated = translator.translate(partial, sourceLang, targetLang)
                    overlay.updateCaption(partial, translated)
                }
            }
        }
    }

    private suspend fun runCloudGroqLoop(recorder: AudioRecord) {
        val apiKey = prefs.groqApiKey
        val sourceLang = prefs.sourceLang
        val targetLang = prefs.targetLang

        overlay.updateStatus("Cloud Groq ($sourceLang → $targetLang)")
        overlay.updateCaption("", "Sẵn sàng — phát video để nghe & dịch!")

        val frameSize = 1600 // 100ms at 16kHz
        val frameBuf = ShortArray(frameSize)
        val chunkSamples = ArrayList<Short>(SAMPLE_RATE * 4)

        var speaking = false
        var silenceFrames = 0
        val rmsThreshold = 320.0
        val maxFrames = 35 // ~3.5 seconds max chunk
        val endSilenceFrames = 7 // ~700ms pause flushes chunk
        var currentFrames = 0

        while (serviceScope.isActive) {
            val read = recorder.read(frameBuf, 0, frameBuf.size)
            if (read <= 0) continue

            val rms = computeRms(frameBuf, read)
            if (rms >= rmsThreshold) {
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

                if (silenceFrames >= endSilenceFrames || currentFrames >= maxFrames) {
                    val pcmToSend = chunkSamples.toShortArray()
                    chunkSamples.clear()
                    speaking = false
                    silenceFrames = 0
                    currentFrames = 0

                    if (pcmToSend.size >= SAMPLE_RATE / 2) {
                        serviceScope.launch {
                            try {
                                val res = groqClient.transcribe(pcmToSend, SAMPLE_RATE, apiKey, sourceLang)
                                val text = res.text.trim()
                                if (text.isNotEmpty() && !isBlankHallucination(text)) {
                                    val srcForTranslate = if (sourceLang == "auto") res.detectedLanguage else sourceLang
                                    val translated = translator.translate(text, srcForTranslate, targetLang)
                                    overlay.updateCaption(text, translated)
                                }
                            } catch (e: Exception) {
                                overlay.updateStatus("Cloud lỗi: ${e.message ?: "Kiểm tra mạng/API key"}")
                            }
                        }
                    }
                }
            }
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

    private fun isBlankHallucination(text: String): Boolean {
        val lower = text.lowercase().trim()
        return lower == "." || lower == "..." || lower == "you" || lower == "thank you." || lower == "thanks for watching!"
    }

    private fun stopResourcesOnly() {
        captureJob?.cancel()
        captureJob = null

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
