package com.livesub.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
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

    private val textColorOptions = listOf(
        "#FFFFFF" to "Trắng",
        "#FDE047" to "Vàng",
        "#38BDF8" to "Xanh dương",
        "#4ADE80" to "Xanh lá",
        "#F472B6" to "Hồng",
        "#0F172A" to "Đen"
    )

    private val bgColorOptions = listOf(
        Prefs.BG_NONE to "Không nền",
        "#000000" to "Đen",
        "#0F172A" to "Tối",
        "#1E293B" to "Xám",
        "#1E3A8A" to "Navy",
        "#FFFFFF" to "Trắng"
    )

    private val textSwatchViews = mutableMapOf<String, View>()
    private val bgSwatchViews = mutableMapOf<String, View>()
    private var isSyncingAppearance = false

    override fun onResume() {
        super.onResume()
        syncAppearanceControlsFromPrefs()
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
        when (prefs.asrEngine) {
            Prefs.ENGINE_DEEPGRAM -> binding.rbDeepgramRealtime.isChecked = true
            Prefs.ENGINE_CLOUD -> binding.rbCloudGroq.isChecked = true
            else -> binding.rbOfflineVosk.isChecked = true
        }
        binding.rgAsrEngine.setOnCheckedChangeListener { _, checkedId ->
            prefs.asrEngine = when (checkedId) {
                R.id.rbDeepgramRealtime -> Prefs.ENGINE_DEEPGRAM
                R.id.rbCloudGroq -> Prefs.ENGINE_CLOUD
                else -> Prefs.ENGINE_OFFLINE
            }
            refreshEnginePanels()
        }

        binding.etDeepgramApiKey.setText(prefs.deepgramApiKey)
        binding.etDeepgramApiKey.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                prefs.deepgramApiKey = s?.toString().orEmpty()
            }
        })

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
        binding.btnModeBilingual.setOnClickListener {
            prefs.showOriginal = true
            updateModeAndAlignPills()
            notifyAppearanceChanged()
        }
        binding.btnModeTranslatedOnly.setOnClickListener {
            prefs.showOriginal = false
            updateModeAndAlignPills()
            notifyAppearanceChanged()
        }

        binding.swAutoHideSilent.setOnCheckedChangeListener { _, isChecked ->
            if (isSyncingAppearance) return@setOnCheckedChangeListener
            prefs.autoHideWhenSilent = isChecked
            notifyAppearanceChanged()
        }

        binding.btnAlignLeft.setOnClickListener {
            prefs.textAlign = Prefs.ALIGN_LEFT
            updateModeAndAlignPills()
            notifyAppearanceChanged()
        }
        binding.btnAlignCenter.setOnClickListener {
            prefs.textAlign = Prefs.ALIGN_CENTER
            updateModeAndAlignPills()
            notifyAppearanceChanged()
        }
        binding.btnAlignRight.setOnClickListener {
            prefs.textAlign = Prefs.ALIGN_RIGHT
            updateModeAndAlignPills()
            notifyAppearanceChanged()
        }

        binding.btnSpeedFast.setOnClickListener {
            prefs.captionSpeed = Prefs.SPEED_FAST
            updateModeAndAlignPills()
        }
        binding.btnSpeedBalanced.setOnClickListener {
            prefs.captionSpeed = Prefs.SPEED_BALANCED
            updateModeAndAlignPills()
        }
        binding.btnSpeedFull.setOnClickListener {
            prefs.captionSpeed = Prefs.SPEED_FULL
            updateModeAndAlignPills()
        }

        binding.seekFontSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (isSyncingAppearance) return
                val sp = 12 + progress
                prefs.fontSizeSp = sp
                binding.tvFontSizeLabel.text = "Cỡ chữ phụ đề: ${sp}sp"
                notifyAppearanceChanged()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.seekOverlayWidth.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (isSyncingAppearance) return
                val pct = 50 + progress
                prefs.overlayWidthPct = pct
                binding.tvWidthLabel.text = "Chiều rộng khung phụ đề: $pct%"
                notifyAppearanceChanged()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.seekOverlayHeight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (isSyncingAppearance) return
                val dp = if (progress <= 0) 0 else (70 + progress * 10).coerceIn(80, 320)
                prefs.overlayHeightDp = dp
                binding.tvHeightLabel.text = formatHeightLabel(dp)
                notifyAppearanceChanged()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.seekBgAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (isSyncingAppearance) return
                prefs.bgAlphaPct = progress
                if (progress > 0 && prefs.bgColorHex == Prefs.BG_NONE) {
                    prefs.bgColorHex = "#0F172A"
                }
                binding.tvBgAlphaLabel.text = formatBgAlphaLabel(progress)
                updateBgSwatchHighlights()
                notifyAppearanceChanged()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        buildTextColorSwatches()
        buildBgColorSwatches()
        syncAppearanceControlsFromPrefs()
    }

    private fun buildTextColorSwatches() {
        binding.layoutTextColorSwatches.removeAllViews()
        textSwatchViews.clear()
        val sizePx = dpToPx(36)
        val marginEndPx = dpToPx(10)

        for ((hex, label) in textColorOptions) {
            val v = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    marginEnd = marginEndPx
                }
                contentDescription = label
                setOnClickListener {
                    prefs.textColorHex = hex
                    updateTextSwatchHighlights()
                    notifyAppearanceChanged()
                }
            }
            binding.layoutTextColorSwatches.addView(v)
            textSwatchViews[hex] = v
        }
    }

    private fun buildBgColorSwatches() {
        binding.layoutBgColorSwatches.removeAllViews()
        bgSwatchViews.clear()
        val marginEndPx = dpToPx(8)

        for ((value, label) in bgColorOptions) {
            val tv = TextView(this).apply {
                layoutParams = if (value == Prefs.BG_NONE) {
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dpToPx(36)
                    ).apply { marginEnd = marginEndPx }
                } else {
                    LinearLayout.LayoutParams(dpToPx(36), dpToPx(36)).apply {
                        marginEnd = marginEndPx
                    }
                }
                gravity = Gravity.CENTER
                if (value == Prefs.BG_NONE) {
                    text = label
                    setPadding(dpToPx(10), 0, dpToPx(10), 0)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                }
                contentDescription = label
                setOnClickListener {
                    if (value == Prefs.BG_NONE) {
                        prefs.bgColorHex = Prefs.BG_NONE
                        prefs.bgAlphaPct = 0
                        isSyncingAppearance = true
                        binding.seekBgAlpha.progress = 0
                        binding.tvBgAlphaLabel.text = formatBgAlphaLabel(0)
                        isSyncingAppearance = false
                    } else {
                        prefs.bgColorHex = value
                        if (prefs.bgAlphaPct <= 0) {
                            prefs.bgAlphaPct = 75
                            isSyncingAppearance = true
                            binding.seekBgAlpha.progress = 75
                            binding.tvBgAlphaLabel.text = formatBgAlphaLabel(75)
                            isSyncingAppearance = false
                        }
                    }
                    updateBgSwatchHighlights()
                    notifyAppearanceChanged()
                }
            }
            binding.layoutBgColorSwatches.addView(tv)
            bgSwatchViews[value] = tv
        }
    }

    private fun syncAppearanceControlsFromPrefs() {
        isSyncingAppearance = true
        binding.swAutoHideSilent.isChecked = prefs.autoHideWhenSilent
        updateModeAndAlignPills()

        binding.seekFontSize.progress = (prefs.fontSizeSp - 12).coerceIn(0, 16)
        binding.tvFontSizeLabel.text = "Cỡ chữ phụ đề: ${prefs.fontSizeSp}sp"

        binding.seekOverlayWidth.progress = (prefs.overlayWidthPct - 50).coerceIn(0, 50)
        binding.tvWidthLabel.text = "Chiều rộng khung phụ đề: ${prefs.overlayWidthPct}%"

        val hDp = prefs.overlayHeightDp
        val hProgress = if (hDp <= 0) 0 else ((hDp - 70) / 10).coerceIn(1, 25)
        binding.seekOverlayHeight.progress = hProgress
        binding.tvHeightLabel.text = formatHeightLabel(hDp)

        binding.seekBgAlpha.progress = prefs.bgAlphaPct.coerceIn(0, 100)
        binding.tvBgAlphaLabel.text = formatBgAlphaLabel(prefs.bgAlphaPct)

        updateTextSwatchHighlights()
        updateBgSwatchHighlights()
        isSyncingAppearance = false
    }

    private fun updateModeAndAlignPills() {
        styleTogglePill(binding.btnModeBilingual, prefs.showOriginal)
        styleTogglePill(binding.btnModeTranslatedOnly, !prefs.showOriginal)
        styleTogglePill(binding.btnAlignLeft, prefs.textAlign == Prefs.ALIGN_LEFT)
        styleTogglePill(binding.btnAlignCenter, prefs.textAlign != Prefs.ALIGN_LEFT && prefs.textAlign != Prefs.ALIGN_RIGHT)
        styleTogglePill(binding.btnAlignRight, prefs.textAlign == Prefs.ALIGN_RIGHT)
        styleTogglePill(binding.btnSpeedFast, prefs.captionSpeed == Prefs.SPEED_FAST)
        styleTogglePill(binding.btnSpeedBalanced, prefs.captionSpeed != Prefs.SPEED_FAST && prefs.captionSpeed != Prefs.SPEED_FULL)
        styleTogglePill(binding.btnSpeedFull, prefs.captionSpeed == Prefs.SPEED_FULL)
    }

    private fun styleTogglePill(tv: TextView, selected: Boolean) {
        val primary = ContextCompat.getColor(this, R.color.primary)
        val strokeColor = if (selected) primary else Color.parseColor("#CBD5E1")
        val fillColor = if (selected) Color.parseColor("#EFF6FF") else Color.parseColor("#F1F5F9")
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(10).toFloat()
            setColor(fillColor)
            setStroke(if (selected) dpToPx(2) else dpToPx(1), strokeColor)
        }
        tv.setTextColor(
            if (selected) primary else ContextCompat.getColor(this, R.color.text_secondary)
        )
    }

    private fun updateTextSwatchHighlights() {
        val selected = prefs.textColorHex.uppercase()
        for ((hex, view) in textSwatchViews) {
            val isSelected = hex.uppercase() == selected
            val color = parseColorSafe(hex, Color.WHITE)
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                val strokeWidth = if (isSelected) dpToPx(3) else dpToPx(1)
                val strokeColor = if (isSelected) {
                    ContextCompat.getColor(this@MainActivity, R.color.primary)
                } else {
                    Color.parseColor("#CBD5E1")
                }
                setStroke(strokeWidth, strokeColor)
            }
        }
    }

    private fun updateBgSwatchHighlights() {
        val isNoBg = prefs.bgColorHex == Prefs.BG_NONE || prefs.bgAlphaPct <= 0
        for ((value, view) in bgSwatchViews) {
            val tv = view as? TextView
            if (value == Prefs.BG_NONE) {
                val strokeWidth = if (isNoBg) dpToPx(2) else dpToPx(1)
                val strokeColor = if (isNoBg) {
                    ContextCompat.getColor(this@MainActivity, R.color.primary)
                } else {
                    Color.parseColor("#CBD5E1")
                }
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(18).toFloat()
                    setColor(if (isNoBg) Color.parseColor("#EFF6FF") else Color.parseColor("#F1F5F9"))
                    setStroke(strokeWidth, strokeColor)
                }
                tv?.setTextColor(
                    if (isNoBg) ContextCompat.getColor(this@MainActivity, R.color.primary)
                    else ContextCompat.getColor(this@MainActivity, R.color.text_secondary)
                )
            } else {
                val isSelected = !isNoBg && value.uppercase() == prefs.bgColorHex.uppercase()
                val color = parseColorSafe(value, Color.rgb(15, 23, 42))
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    val strokeWidth = if (isSelected) dpToPx(3) else dpToPx(1)
                    val strokeColor = if (isSelected) {
                        ContextCompat.getColor(this@MainActivity, R.color.primary)
                    } else {
                        Color.parseColor("#CBD5E1")
                    }
                    setStroke(strokeWidth, strokeColor)
                }
            }
        }
    }

    private fun formatHeightLabel(dp: Int): String {
        return if (dp <= 0) "Chiều cao khung phụ đề: Tự động" else "Chiều cao khung phụ đề: ${dp}dp"
    }

    private fun formatBgAlphaLabel(pct: Int): String {
        return if (pct <= 0) "Độ đậm nền khung phụ đề: 0% (Không nền)" else "Độ đậm nền khung phụ đề: $pct%"
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), resources.displayMetrics
        ).toInt()
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun refreshEnginePanels() {
        val engine = prefs.asrEngine
        binding.layoutDeepgramPanel.visibility = if (engine == Prefs.ENGINE_DEEPGRAM) View.VISIBLE else View.GONE
        binding.layoutCloudPanel.visibility = if (engine == Prefs.ENGINE_CLOUD) View.VISIBLE else View.GONE
        binding.layoutOfflinePanel.visibility = if (engine == Prefs.ENGINE_OFFLINE) View.VISIBLE else View.GONE
        if (engine == Prefs.ENGINE_OFFLINE) refreshOfflineModelStatus()
    }

    private fun refreshOfflineModelStatus() {
        if (prefs.asrEngine != Prefs.ENGINE_OFFLINE) return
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
        when (prefs.asrEngine) {
            Prefs.ENGINE_DEEPGRAM -> {
                if (prefs.deepgramApiKey.isBlank()) {
                    toast("Vui lòng nhập Deepgram API Key ($200 free tại console.deepgram.com).")
                    return
                }
            }
            Prefs.ENGINE_CLOUD -> {
                if (prefs.groqApiKey.isBlank()) {
                    toast("Vui lòng nhập Groq API Key miễn phí hoặc chuyển sang Deepgram/Offline.")
                    return
                }
            }
            else -> {
                val effectiveCode = if (prefs.sourceLang == "auto") "en" else prefs.sourceLang
                if (!VoskModelManager.isDownloaded(this, effectiveCode)) {
                    toast("Vui lòng bấm 'Tải model Offline' trước khi bắt đầu!")
                    return
                }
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
