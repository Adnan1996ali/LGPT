package com.ai.lgpt.me.storage

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.ai.lgpt.me.data.model.ModelFormat
import com.ai.lgpt.me.data.model.StorageMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class StorageResolutionResult(
    val displayName: String,
    val format: ModelFormat,
    val resolvedPath: String,
    val copiedToAppData: Boolean,
    val reasonAr: String
)

class ModelStorageManager(private val context: Context) {
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }

    suspend fun resolveModelStorage(uri: Uri, mode: StorageMode): StorageResolutionResult =
        withContext(Dispatchers.IO) {
            val displayName = queryDisplayName(uri) ?: "model_${System.currentTimeMillis()}"
            val sizeBytes = queryFileSize(uri)
            val format = detectModelFormat(displayName)
            val freeBytes = StatFs(context.filesDir.absolutePath).availableBytes
            val requiredBytes = (sizeBytes * 1.15).toLong() + (128L * 1024L * 1024L)

            val directFilePath = tryGetFastLocalPath(uri)
            val isSlowOrTemporary = directFilePath == null || isTemporaryOrCloudUri(uri) || !isPathFast(directFilePath)

            val shouldCopy = when (mode) {
                StorageMode.COPY_TO_APP_DATA -> freeBytes > requiredBytes
                StorageMode.RUN_FROM_PATH -> false
                StorageMode.AUTO -> isSlowOrTemporary && freeBytes > requiredBytes
            }

            if (shouldCopy) {
                val destFile = File(modelsDir, displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
                copyUriToFile(uri, destFile)
                StorageResolutionResult(
                    displayName = displayName,
                    format = format,
                    resolvedPath = destFile.absolutePath,
                    copiedToAppData = true,
                    reasonAr = if (mode == StorageMode.COPY_TO_APP_DATA) {
                        "تم نسخ النموذج إلى بيانات التطبيق الخاصة حسب اختيارك لتسريع القراءة."
                    } else {
                        "المسار الأصلي بطيء أو مؤقت وتتوفر مساحة كافية، لذا تم النسخ لبيانات التطبيق الخاصة."
                    }
                )
            } else {
                val reason = when {
                    mode == StorageMode.RUN_FROM_PATH -> "تم تشغيل النموذج مباشرة من مساره لتوفير المساحة."
                    isSlowOrTemporary && freeBytes <= requiredBytes -> "المساحة الداخلية غير كافية للنسخ، سيتم التشغيل من المسار مباشرة."
                    else -> "المسار الأصلي سريع ومناسب، لذا سيتم التشغيل مباشرة لتوفير مساحة التخزين."
                }
                StorageResolutionResult(
                    displayName = displayName,
                    format = format,
                    resolvedPath = directFilePath ?: uri.toString(),
                    copiedToAppData = false,
                    reasonAr = reason
                )
            }
        }

    fun detectModelFormat(fileName: String): ModelFormat {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".gguf") -> ModelFormat.GGUF
            lower.endsWith(".task") || lower.endsWith(".bin") || lower.endsWith(".litertlm") ->
                ModelFormat.EDGE_GALLERY_TASK
            else -> ModelFormat.UNKNOWN
        }
    }

    private fun isTemporaryOrCloudUri(uri: Uri): Boolean {
        val authority = uri.authority?.lowercase().orEmpty()
        return authority.contains("docs") || authority.contains("drive") || authority.contains("cloud")
    }

    private fun tryGetFastLocalPath(uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        if (DocumentsContract.isDocumentUri(context, uri)) {
            val docId = DocumentsContract.getDocumentId(uri)
            if (uri.authority == "com.android.externalstorage.documents" && docId.startsWith("primary:")) {
                val candidate = File("/storage/emulated/0/" + docId.removePrefix("primary:"))
                if (candidate.exists() && candidate.canRead()) return candidate.absolutePath
            }
        }
        return null
    }

    private fun isPathFast(path: String): Boolean {
        val file = File(path)
        if (!file.exists() || !file.canRead()) return false
        return runCatching {
            val buf = ByteArray(64 * 1024)
            val start = SystemClock.elapsedRealtimeNanos()
            file.inputStream().use { it.read(buf) }
            val elapsedMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
            elapsedMs < 25.0
        }.getOrDefault(false)
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        val temp = File(dest.parentFile, "${dest.name}.tmp")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(temp).use { output -> input.copyTo(output, bufferSize = 256 * 1024) }
        } ?: error("تعذّر فتح ملف النموذج المختار.")
        if (dest.exists()) dest.delete()
        temp.renameTo(dest)
    }

    private fun queryDisplayName(uri: Uri): String? =
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        } ?: uri.lastPathSegment

    private fun queryFileSize(uri: Uri): Long =
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getLong(idx) else 0L
        } ?: 0L
}
