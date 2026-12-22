package com.livesub.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

object VoskModelManager {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun modelsRoot(context: Context): File {
        return File(context.filesDir, "vosk-models").apply { mkdirs() }
    }

    private fun langDir(context: Context, langCode: String): File {
        return File(modelsRoot(context), langCode)
    }

    fun findModelDir(context: Context, langCode: String): File? {
        val base = langDir(context, langCode)
        if (!base.exists()) return null
        if (isValidVoskModelDir(base)) return base
        val children = base.listFiles()?.filter { it.isDirectory } ?: return null
        return children.firstOrNull { isValidVoskModelDir(it) }
    }

    private fun isValidVoskModelDir(dir: File): Boolean {
        return File(dir, "am").isDirectory && File(dir, "conf").isDirectory
    }

    fun isDownloaded(context: Context, langCode: String): Boolean {
        return findModelDir(context, langCode) != null
    }

    suspend fun downloadAndExtract(
        context: Context,
        lang: LangItem,
        onProgress: (percent: Int, message: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val url = lang.voskModelUrl
            ?: return@withContext Result.failure(IllegalArgumentException("Ngôn ngữ này chưa có model Offline."))

        val tempZip = File(context.cacheDir, "vosk-${lang.code}.zip")
        val targetBase = langDir(context, lang.code)

        try {
            onProgress(0, "Đang kết nối tải model ${lang.displayName}...")
            val request = Request.Builder().url(url).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Tải model thất bại (HTTP ${response.code})")
                }
                val body = response.body ?: throw IllegalStateException("Dữ liệu tải về trống")
                val totalBytes = body.contentLength()
                var downloaded = 0L
                val buffer = ByteArray(16 * 1024)

                BufferedInputStream(body.byteStream()).use { input ->
                    FileOutputStream(tempZip).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 80) / totalBytes).toInt().coerceIn(0, 80)
                                onProgress(pct, "Đang tải ${lang.displayName}... ${(downloaded / (1024 * 1024))} MB")
                            }
                        }
                    }
                }
            }

            onProgress(85, "Đang giải nén model...")
            if (targetBase.exists()) targetBase.deleteRecursively()
            targetBase.mkdirs()
            val canonicalBase = targetBase.canonicalPath + File.separator

            ZipInputStream(BufferedInputStream(tempZip.inputStream())).use { zis ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val outFile = File(targetBase, entry.name)
                    if (!outFile.canonicalPath.startsWith(canonicalBase)) {
                        throw SecurityException("Phát hiện đường dẫn không an toàn trong file zip: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read == -1) break
                                fos.write(buffer, 0, read)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }

            val modelDir = findModelDir(context, lang.code)
                ?: throw IllegalStateException("Không tìm thấy dữ liệu model hợp lệ sau khi giải nén.")

            onProgress(100, "Sẵn sàng Offline!")
            Result.success(modelDir)
        } catch (e: Exception) {
            targetBase.deleteRecursively()
            Result.failure(e)
        } finally {
            if (tempZip.exists()) tempZip.delete()
        }
    }
}
