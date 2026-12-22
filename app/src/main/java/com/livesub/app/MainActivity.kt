package com.livesub.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.livesub.app.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs
    private var isDownloadingModel = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val running = intent?.getBooleanExtra(AudioCaptureService.EXTRA_RUNNING, false) ?: false
            renderRunningState(running)
        }
    }

    private val overlayPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            proceedStartAfterOverlayCheck()
        } else {
            toast("Cần cấp quyền 'Hiển thị trên ứng dụng khác' để hiện phụ đề nổi.")
        }
    }

    private val runtimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val recordGranted = results[Manifest.permission.RECORD_AUDIO]
            ?: (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        if (!recordGranted) {
            toast("Cần quyền ghi âm để thu âm thanh video/web.")
            return@registerForActivityResult
        }
        proceedStartAfterAudioPerm()
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startCaptureService(result.resultCode, result.data)
        } else {
            toast("Bạn đã hủy cấp quyền thu âm thanh hệ thống.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = Prefs(this)

        setupLanguageSpinners()
        setupEngineAndSourceControls()
        setupAppearanceControls()

        binding.btnDownloadModel.setOnClickListener {
            downloadSelectedOfflineModel()
        }

        binding.btnToggleCapture.setOnClickListener {
            if (AudioCaptureService.isRunning) {
                stopCaptureService()
            } else {
                startCaptureFlow()
            }
        }

        renderRunningState(AudioCaptureService.isRunning)
        refreshEnginePanels()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(AudioCaptureService.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(stateReceiver, filter)
        }
        renderRunningState(AudioCaptureService.isRunning)
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: Exception) {}
    }

    private fun setupLanguageSpinners() {
        val srcNames = LangCatalog.SOURCE_LANGUAGES.map { it.displayName }
        binding.spinnerSourceLang.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, srcNames
        )
        val initialSrcIdx = LangCatalog.SOURCE_LANGUAGES.indexOfFirst { it.code == prefs.sourceLang }.coerceAtLeast(0)
        binding.spinnerSourceLang.setSelection(initialSrcIdx)
        binding.spinnerSourceLang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.sourceLang = LangCatalog.SOURCE_LANGUAGES[position].code
                refreshOfflineModelStatus()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val tgtNames = LangCatalog.TARGET_LANGUAGES.map { it.displayName }
        binding.spinnerTargetLang.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, tgtNames
        )
        val initialTgtIdx = LangCatalog.TARGET_LANGUAGES.indexOfFirst { it.code == prefs.targetLang }.coerceAtLeast(0)
        binding.spinnerTargetLang.setSelection(initialTgtIdx)
        binding.spinnerTargetLang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.targetLang = LangCatalog.TARGET_LANGUAGES[position].code
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupEngineAndSourceControls() {
        if (prefs.asrEngine == Prefs.ENGINE_CLOUD) {
            binding.rbCloudGroq.isChecked = true
        } else {
            binding.rbOfflineVosk.isChecked = true
        }
        binding.rgAsrEngine.setOnCheckedChangeListener { _, checkedId ->
            prefs.asrEngine = if (checkedId == R.id.rbCloudGroq) {
                Prefs.ENGINE_CLOUD
            } else {
                Prefs.ENGINE_OFFLINE
            }
            refreshEnginePanels()
        }

        binding.etGroqApiKey.setText(prefs.groqApiKey)
        binding.etGroqApiKey.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                prefs.groqApiKey = s?.toString().orEmpty()
            }
        })

        if (prefs.audioSource == Prefs.AUDIO_MIC) {
            binding.rbMicAudio.isChecked = true
        } else {
            binding.rbInternalAudio.isChecked = true
        }
        binding.rgAudioSource.setOnCheckedChangeListener { _, checkedId ->
            prefs.audioSource = if (checkedId == R.id.rbMicAudio) {
                Prefs.AUDIO_MIC
            } else {
                Prefs.AUDIO_INTERNAL
            }
        }
    }

    private fun setupAppearanceControls() {
        binding.swShowOriginal.isChecked = prefs.showOriginal
        binding.swShowOriginal.setOnCheckedChangeListener { _, isChecked ->
            prefs.showOriginal = isChecked
            notifyAppearanceChanged()
        }

        binding.seekFontSize.progress = (prefs.fontSizeSp - 12).coerceIn(0, 16)
        binding.tvFontSizeLabel.text = "Cỡ chữ phụ đề: ${prefs.fontSizeSp}sp"
        binding.seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val sp = 12 + progress
                prefs.fontSizeSp = sp
                binding.tvFontSizeLabel.text = "Cỡ chữ phụ đề: ${sp}sp"
                notifyAppearanceChanged()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.seekBgAlpha.progress = (prefs.bgAlphaPct - 20).coerceIn(0, 75)
        binding.tvBgAlphaLabel.text = "Độ đậm nền khung phụ đề: ${prefs.bgAlphaPct}%"
        binding.seekBgAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 20 + progress
                prefs.bgAlphaPct = pct
                binding.tvBgAlphaLabel.text = "Độ đậm nền khung phụ đề: $pct%"
                notifyAppearanceChanged()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun refreshEnginePanels() {
        val isCloud = prefs.asrEngine == Prefs.ENGINE_CLOUD
        binding.layoutCloudPanel.visibility = if (isCloud) View.VISIBLE else View.GONE
        binding.layoutOfflinePanel.visibility = if (isCloud) View.GONE else View.VISIBLE
        if (!isCloud) refreshOfflineModelStatus()
    }

    private fun refreshOfflineModelStatus() {
        if (prefs.asrEngine == Prefs.ENGINE_CLOUD) return
        val effectiveCode = if (prefs.sourceLang == "auto") "en" else prefs.sourceLang
        val lang = LangCatalog.findByCode(effectiveCode)
        val ready = VoskModelManager.isDownloaded(this, lang.code)

        if (ready) {
            binding.tvModelStatus.text = "Đã sẵn sàng Offline: ${lang.displayName}"
            binding.btnDownloadModel.text = "Tải lại model (${lang.voskSizeLabel})"
        } else {
            val autoNote = if (prefs.sourceLang == "auto") " (Offline dùng mặc định English)" else ""
            binding.tvModelStatus.text = "Chưa tải model Offline cho ${lang.displayName} (${lang.voskSizeLabel})$autoNote"
            binding.btnDownloadModel.text = "Tải model Offline (${lang.voskSizeLabel})"
        }
    }

    private fun downloadSelectedOfflineModel() {
        if (isDownloadingModel) return
        val effectiveCode = if (prefs.sourceLang == "auto") "en" else prefs.sourceLang
        val lang = LangCatalog.findByCode(effectiveCode)

        isDownloadingModel = true
        binding.btnDownloadModel.isEnabled = false
        binding.progressModelDownload.visibility = View.VISIBLE
        binding.progressModelDownload.progress = 0

        lifecycleScope.launch {
            val result = VoskModelManager.downloadAndExtract(this@MainActivity, lang) { pct, msg ->
                runOnUiThread {
                    binding.progressModelDownload.progress = pct
                    binding.tvModelStatus.text = msg
                }
            }
            isDownloadingModel = false
            binding.btnDownloadModel.isEnabled = true
            binding.progressModelDownload.visibility = View.GONE
            if (result.isSuccess) {
                toast("Đã tải xong model Offline ${lang.displayName}!")
            } else {
                toast("Lỗi tải model: ${result.exceptionOrNull()?.message ?: "Thử lại sau"}")
            }
            refreshOfflineModelStatus()
        }
    }

    private fun startCaptureFlow() {
        if (prefs.asrEngine == Prefs.ENGINE_CLOUD) {
            if (prefs.groqApiKey.isBlank()) {
                toast("Vui lòng nhập Groq API Key miễn phí hoặc chuyển sang chế độ Offline (Vosk).")
                return
            }
        } else {
            val effectiveCode = if (prefs.sourceLang == "auto") "en" else prefs.sourceLang
            if (!VoskModelManager.isDownloaded(this, effectiveCode)) {
                toast("Vui lòng bấm 'Tải model Offline' trước khi bắt đầu!")
                return
            }
        }

        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermLauncher.launch(intent)
            return
        }

        proceedStartAfterOverlayCheck()
    }

    private fun proceedStartAfterOverlayCheck() {
        val permsToRequest = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permsToRequest.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            permsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (permsToRequest.isNotEmpty()) {
            runtimePermLauncher.launch(permsToRequest.toTypedArray())
        } else {
            proceedStartAfterAudioPerm()
        }
    }

    private fun proceedStartAfterAudioPerm() {
        if (prefs.audioSource == Prefs.AUDIO_INTERNAL) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
        } else {
            startCaptureService(Activity.RESULT_CANCELED, null)
        }
    }

    private fun startCaptureService(resultCode: Int, projectionData: Intent?) {
        val intent = Intent(this, AudioCaptureService::class.java).apply {
            action = AudioCaptureService.ACTION_START
            putExtra(AudioCaptureService.EXTRA_RESULT_CODE, resultCode)
            if (projectionData != null) {
                putExtra(AudioCaptureService.EXTRA_PROJECTION_DATA, projectionData)
            }
        }
        ContextCompat.startForegroundService(this, intent)
        renderRunningState(true)
    }

    private fun stopCaptureService() {
        val intent = Intent(this, AudioCaptureService::class.java).apply {
            action = AudioCaptureService.ACTION_STOP
        }
        startService(intent)
        renderRunningState(false)
    }

    private fun notifyAppearanceChanged() {
        if (!AudioCaptureService.isRunning) return
        val intent = Intent(this, AudioCaptureService::class.java).apply {
            action = AudioCaptureService.ACTION_UPDATE_APPEARANCE
        }
        startService(intent)
    }

    private fun renderRunningState(running: Boolean) {
        if (running) {
            binding.tvStatusBadge.text = getString(R.string.status_running)
            binding.tvStatusBadge.setBackgroundColor(ContextCompat.getColor(this, R.color.status_active_bg))
            binding.tvStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.status_active_text))
            binding.btnToggleCapture.text = getString(R.string.btn_stop)
            binding.btnToggleCapture.setBackgroundColor(ContextCompat.getColor(this, R.color.danger))
        } else {
            binding.tvStatusBadge.text = getString(R.string.status_stopped)
            binding.tvStatusBadge.setBackgroundColor(ContextCompat.getColor(this, R.color.status_idle_bg))
            binding.tvStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.status_idle_text))
            binding.btnToggleCapture.text = getString(R.string.btn_start)
            binding.btnToggleCapture.setBackgroundColor(ContextCompat.getColor(this, R.color.primary))
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }
}
