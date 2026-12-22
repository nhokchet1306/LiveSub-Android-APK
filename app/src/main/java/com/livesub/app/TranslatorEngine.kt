package com.livesub.app

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class TranslatorEngine {
    private val mutex = Mutex()
    private var activeTranslator: Translator? = null
    private var activePair: Pair<String, String>? = null
    @Volatile
    private var readyPair: Pair<String, String>? = null

    fun isModelReady(sourceCode: String, targetCode: String): Boolean {
        val srcNorm = LangCatalog.normalizeCode(sourceCode)
        val tgtNorm = LangCatalog.normalizeCode(targetCode)
        if (srcNorm == tgtNorm) return true
        val srcMl = LangCatalog.findByCode(srcNorm).mlKitCode ?: return true
        val tgtMl = LangCatalog.findByCode(tgtNorm).mlKitCode ?: return true
        return readyPair == (srcMl to tgtMl)
    }

    suspend fun ensureModelReady(
        sourceCode: String,
        targetCode: String,
        onDownloading: (() -> Unit)? = null
    ): Boolean {
        val srcNorm = LangCatalog.normalizeCode(sourceCode)
        val tgtNorm = LangCatalog.normalizeCode(targetCode)
        if (srcNorm == tgtNorm) return true

        val srcMl = LangCatalog.findByCode(srcNorm).mlKitCode ?: return true
        val tgtMl = LangCatalog.findByCode(tgtNorm).mlKitCode ?: return true
        val pair = srcMl to tgtMl

        return mutex.withLock {
            try {
                if (readyPair == pair && activeTranslator != null) {
                    return@withLock true
                }
                onDownloading?.invoke()
                if (activePair != pair || activeTranslator == null) {
                    activeTranslator?.close()
                    val options = TranslatorOptions.Builder()
                        .setSourceLanguage(srcMl)
                        .setTargetLanguage(tgtMl)
                        .build()
                    activeTranslator = Translation.getClient(options)
                    activePair = pair
                    readyPair = null
                }
                val translator = activeTranslator ?: return@withLock false
                val conditions = DownloadConditions.Builder().build()
                awaitTask(translator.downloadModelIfNeeded(conditions))
                readyPair = pair
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    suspend fun translate(text: String, sourceCode: String, targetCode: String): String {
        val clean = text.trim()
        if (clean.isEmpty()) return ""

        val srcNorm = LangCatalog.normalizeCode(sourceCode)
        val tgtNorm = LangCatalog.normalizeCode(targetCode)
        if (srcNorm == tgtNorm) return clean

        val srcMl = LangCatalog.findByCode(srcNorm).mlKitCode ?: return clean
        val tgtMl = LangCatalog.findByCode(tgtNorm).mlKitCode ?: return clean
        val pair = srcMl to tgtMl

        return mutex.withLock {
            try {
                if (activePair != pair || activeTranslator == null) {
                    activeTranslator?.close()
                    val options = TranslatorOptions.Builder()
                        .setSourceLanguage(srcMl)
                        .setTargetLanguage(tgtMl)
                        .build()
                    activeTranslator = Translation.getClient(options)
                    activePair = pair
                    readyPair = null
                }

                val translator = activeTranslator ?: return@withLock clean
                if (readyPair != pair) {
                    val conditions = DownloadConditions.Builder().build()
                    awaitTask(translator.downloadModelIfNeeded(conditions))
                    readyPair = pair
                }

                awaitTask(translator.translate(clean))
            } catch (e: Exception) {
                clean
            }
        }
    }

    fun close() {
        activeTranslator?.close()
        activeTranslator = null
        activePair = null
        readyPair = null
    }

    private suspend fun <T> awaitTask(task: com.google.android.gms.tasks.Task<T>): T {
        return suspendCancellableCoroutine { cont ->
            task.addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }.addOnFailureListener { err ->
                if (cont.isActive) cont.resumeWithException(err)
            }
        }
    }
}
