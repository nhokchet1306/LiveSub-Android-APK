package com.livesub.app

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("livesub_prefs", Context.MODE_PRIVATE)

    var sourceLang: String
        get() = sp.getString(KEY_SOURCE_LANG, "en") ?: "en"
        set(value) = sp.edit().putString(KEY_SOURCE_LANG, value).apply()

    var targetLang: String
        get() = sp.getString(KEY_TARGET_LANG, "vi") ?: "vi"
        set(value) = sp.edit().putString(KEY_TARGET_LANG, value).apply()

    var audioSource: String
        get() = sp.getString(KEY_AUDIO_SOURCE, AUDIO_INTERNAL) ?: AUDIO_INTERNAL
        set(value) = sp.edit().putString(KEY_AUDIO_SOURCE, value).apply()

    var asrEngine: String
        get() = sp.getString(KEY_ASR_ENGINE, ENGINE_OFFLINE) ?: ENGINE_OFFLINE
        set(value) = sp.edit().putString(KEY_ASR_ENGINE, value).apply()

    var groqApiKey: String
        get() = sp.getString(KEY_GROQ_API_KEY, "") ?: ""
        set(value) = sp.edit().putString(KEY_GROQ_API_KEY, value.trim()).apply()

    var deepgramApiKey: String
        get() = sp.getString(KEY_DEEPGRAM_API_KEY, "") ?: ""
        set(value) = sp.edit().putString(KEY_DEEPGRAM_API_KEY, value.trim()).apply()

    var showOriginal: Boolean
        get() = sp.getBoolean(KEY_SHOW_ORIGINAL, true)
        set(value) = sp.edit().putBoolean(KEY_SHOW_ORIGINAL, value).apply()

    var autoHideWhenSilent: Boolean
        get() = sp.getBoolean(KEY_AUTO_HIDE_SILENT, true)
        set(value) = sp.edit().putBoolean(KEY_AUTO_HIDE_SILENT, value).apply()

    var fontSizeSp: Int
        get() = sp.getInt(KEY_FONT_SIZE_SP, 16)
        set(value) = sp.edit().putInt(KEY_FONT_SIZE_SP, value.coerceIn(12, 28)).apply()

    var bgAlphaPct: Int
        get() = sp.getInt(KEY_BG_ALPHA_PCT, 80)
        set(value) = sp.edit().putInt(KEY_BG_ALPHA_PCT, value.coerceIn(0, 100)).apply()

    var overlayWidthPct: Int
        get() = sp.getInt(KEY_OVERLAY_WIDTH_PCT, 90)
        set(value) = sp.edit().putInt(KEY_OVERLAY_WIDTH_PCT, value.coerceIn(50, 100)).apply()

    var overlayHeightDp: Int
        get() = sp.getInt(KEY_OVERLAY_HEIGHT_DP, 0)
        set(value) = sp.edit().putInt(KEY_OVERLAY_HEIGHT_DP, if (value <= 0) 0 else value.coerceIn(80, 320)).apply()

    var textColorHex: String
        get() = sp.getString(KEY_TEXT_COLOR, "#FFFFFF") ?: "#FFFFFF"
        set(value) = sp.edit().putString(KEY_TEXT_COLOR, value.trim()).apply()

    var bgColorHex: String
        get() = sp.getString(KEY_BG_COLOR, "#0F172A") ?: "#0F172A"
        set(value) = sp.edit().putString(KEY_BG_COLOR, value.trim()).apply()

    var textAlign: String
        get() = sp.getString(KEY_TEXT_ALIGN, ALIGN_CENTER) ?: ALIGN_CENTER
        set(value) = sp.edit().putString(KEY_TEXT_ALIGN, value.trim()).apply()

    var captionSpeed: String
        get() = sp.getString(KEY_CAPTION_SPEED, SPEED_BALANCED) ?: SPEED_BALANCED
        set(value) = sp.edit().putString(KEY_CAPTION_SPEED, value.trim()).apply()

    var overlayX: Int
        get() = sp.getInt(KEY_OVERLAY_X, 24)
        set(value) = sp.edit().putInt(KEY_OVERLAY_X, value).apply()

    var overlayY: Int
        get() = sp.getInt(KEY_OVERLAY_Y, 180)
        set(value) = sp.edit().putInt(KEY_OVERLAY_Y, value).apply()

    companion object {
        const val AUDIO_INTERNAL = "internal"
        const val AUDIO_MIC = "mic"
        const val ENGINE_OFFLINE = "offline"
        const val ENGINE_CLOUD = "cloud"
        const val ENGINE_DEEPGRAM = "deepgram"
        const val BG_NONE = "none"
        const val ALIGN_LEFT = "left"
        const val ALIGN_CENTER = "center"
        const val ALIGN_RIGHT = "right"
        const val SPEED_FAST = "fast"
        const val SPEED_BALANCED = "balanced"
        const val SPEED_FULL = "full"

        private const val KEY_SOURCE_LANG = "source_lang"
        private const val KEY_TARGET_LANG = "target_lang"
        private const val KEY_AUDIO_SOURCE = "audio_source"
        private const val KEY_ASR_ENGINE = "asr_engine"
        private const val KEY_GROQ_API_KEY = "groq_api_key"
        private const val KEY_DEEPGRAM_API_KEY = "deepgram_api_key"
        private const val KEY_SHOW_ORIGINAL = "show_original"
        private const val KEY_AUTO_HIDE_SILENT = "auto_hide_silent"
        private const val KEY_FONT_SIZE_SP = "font_size_sp"
        private const val KEY_BG_ALPHA_PCT = "bg_alpha_pct"
        private const val KEY_OVERLAY_WIDTH_PCT = "overlay_width_pct"
        private const val KEY_OVERLAY_HEIGHT_DP = "overlay_height_dp"
        private const val KEY_TEXT_COLOR = "overlay_text_color"
        private const val KEY_BG_COLOR = "overlay_bg_color"
        private const val KEY_TEXT_ALIGN = "overlay_text_align"
        private const val KEY_CAPTION_SPEED = "overlay_caption_speed"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
    }
}
