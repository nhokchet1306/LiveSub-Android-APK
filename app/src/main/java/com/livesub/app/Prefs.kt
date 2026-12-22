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

    var showOriginal: Boolean
        get() = sp.getBoolean(KEY_SHOW_ORIGINAL, true)
        set(value) = sp.edit().putBoolean(KEY_SHOW_ORIGINAL, value).apply()

    var fontSizeSp: Int
        get() = sp.getInt(KEY_FONT_SIZE_SP, 16)
        set(value) = sp.edit().putInt(KEY_FONT_SIZE_SP, value.coerceIn(12, 28)).apply()

    var bgAlphaPct: Int
        get() = sp.getInt(KEY_BG_ALPHA_PCT, 80)
        set(value) = sp.edit().putInt(KEY_BG_ALPHA_PCT, value.coerceIn(20, 95)).apply()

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

        private const val KEY_SOURCE_LANG = "source_lang"
        private const val KEY_TARGET_LANG = "target_lang"
        private const val KEY_AUDIO_SOURCE = "audio_source"
        private const val KEY_ASR_ENGINE = "asr_engine"
        private const val KEY_GROQ_API_KEY = "groq_api_key"
        private const val KEY_SHOW_ORIGINAL = "show_original"
        private const val KEY_FONT_SIZE_SP = "font_size_sp"
        private const val KEY_BG_ALPHA_PCT = "bg_alpha_pct"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
    }
}
