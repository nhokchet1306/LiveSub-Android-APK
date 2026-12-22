package com.livesub.app

import com.google.mlkit.nl.translate.TranslateLanguage

data class LangItem(
    val code: String,
    val displayName: String,
    val mlKitCode: String?,
    val voskModelUrl: String?,
    val voskSizeLabel: String
)

object LangCatalog {
    val SOURCE_LANGUAGES: List<LangItem> = listOf(
        LangItem(
            code = "auto",
            displayName = "Tự nhận diện (Cloud)",
            mlKitCode = null,
            voskModelUrl = null,
            voskSizeLabel = ""
        ),
        LangItem(
            code = "en",
            displayName = "English (Anh)",
            mlKitCode = TranslateLanguage.ENGLISH,
            voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip",
            voskSizeLabel = "~39 MB"
        ),
        LangItem(
            code = "zh",
            displayName = "中文 (Trung)",
            mlKitCode = TranslateLanguage.CHINESE,
            voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip",
            voskSizeLabel = "~42 MB"
        ),
        LangItem(
            code = "ja",
            displayName = "日本語 (Nhật)",
            mlKitCode = TranslateLanguage.JAPANESE,
            voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-ja-0.22.zip",
            voskSizeLabel = "~47 MB"
        ),
        LangItem(
            code = "ko",
            displayName = "한국어 (Hàn)",
            mlKitCode = TranslateLanguage.KOREAN,
            voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-ko-0.22.zip",
            voskSizeLabel = "~83 MB"
        ),
        LangItem(
            code = "ru",
            displayName = "Русский (Nga)",
            mlKitCode = TranslateLanguage.RUSSIAN,
            voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip",
            voskSizeLabel = "~44 MB"
        ),
        LangItem(
            code = "vi",
            displayName = "Tiếng Việt",
            mlKitCode = TranslateLanguage.VIETNAMESE,
            voskModelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-vn-0.4.zip",
            voskSizeLabel = "~32 MB"
        )
    )

    val TARGET_LANGUAGES: List<LangItem> = SOURCE_LANGUAGES.filter { it.code != "auto" }

    fun findByCode(code: String?): LangItem {
        val normalized = normalizeCode(code)
        return SOURCE_LANGUAGES.firstOrNull { it.code == normalized } ?: SOURCE_LANGUAGES[1]
    }

    fun normalizeCode(raw: String?): String {
        val s = (raw ?: "").trim().lowercase()
        return when (s) {
            "en", "english" -> "en"
            "zh", "zh-cn", "zh-tw", "chinese", "mandarin" -> "zh"
            "ja", "jp", "japanese" -> "ja"
            "ko", "kr", "korean" -> "ko"
            "ru", "russian" -> "ru"
            "vi", "vn", "vietnamese" -> "vi"
            "auto" -> "auto"
            else -> "en"
        }
    }
}
