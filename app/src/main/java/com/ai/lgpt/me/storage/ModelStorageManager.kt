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
            val isContentUri = uri.scheme.equals("content", ignoreCase = true)

            val shouldCopy = when (mode) {
                StorageMode.COPY_TO_APP_DATA -> true
                StorageMode.RUN_FROM_PATH -> false
                StorageMode.AUTO -> isSlowOrTemporary && (sizeBytes <= 0L || freeBytes > requiredBytes)
            }

            if (shouldCopy) {
                if (sizeBytes > 0L && freeBytes <= requiredBytes) {
                    throw IllegalStateException("المساحة الداخلية غير كافية لنسخ النموذج. المساحة المطلوبة تقريباً: ${formatBytes(requiredBytes)}، والمتاحة: ${formatBytes(freeBytes)}.")
                }
                val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "model_${System.currentTimeMillis()}" }
                val destFile = File(modelsDir, safeName)
                copyUriToFile(uri, destFile)
                StorageResolutionResult(
                    displayName = displayName,
                    format = format,
                    resolvedPath = destFile.absolutePath,
                    copiedToAppData = true,
                    reasonAr = if (mode == StorageMode.COPY_TO_APP_DATA) {
                        "تم نسخ النموذج إلى بيانات التطبيق الخاصة حسب اختيارك لتسريع القراءة وضمان الاستقرار."
                    } else {
                        "المسار الأصلي بطيء/مؤقت أو غير مباشر، لذا تم النسخ إلى بيانات التطبيق لضمان توافق محرك GGUF المحلي."
                    }
                )
            } else {
                val resolved = directFilePath
                if (resolved.isNullOrBlank() && isContentUri) {
                    throw IllegalStateException("لا يمكن تشغيل هذا النموذج مباشرة من مسار content://. اختر وضع النسخ أو فعّل الوضع التلقائي.")
                }
                val reason = when {
                    mode == StorageMode.RUN_FROM_PATH && resolved != null -> "تم تشغيل النموذج مباشرة من مساره المحلي لتوفير مساحة التخزين."
                    mode == StorageMode.RUN_FROM_PATH && resolved == null -> "تم اختيار التشغيل المباشر من المسار، لكن لم يتم العثور على مسار ملف محلي مباشر."
                    isSlowOrTemporary && (sizeBytes > 0L && freeBytes <= requiredBytes) -> "المسار الأصلي غير مثالي لكن المساحة الداخلية غير كافية للنسخ، لذا سيتم التشغيل من المسار المحلي المباشر."
                    else -> "المسار الأصلي سريع ومناسب، لذا سيتم التشغيل مباشرة لتوفير مساحة التخزين."
                }
                StorageResolutionResult(
                    displayName = displayName,
                    format = format,
                    resolvedPath = resolved ?: uri.toString(),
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
            val authority = uri.authority.orEmpty()
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull().orEmpty()
            if (authority == "com.android.externalstorage.documents" && docId.startsWith("primary:")) {
                val candidate = File("/storage/emulated/0/" + docId.removePrefix("primary:"))
                if (candidate.exists() && candidate.canRead()) return candidate.absolutePath
            }
            if (authority == "com.android.providers.downloads.documents") {
                val rawId = docId.removePrefix("raw:")
                val candidate = File("/storage/emulated/0/Download/$rawId")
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
            elapsedMs < 30.0
        }.getOrDefault(false)
    }

    private fun copyUriToFile(uri: Uri, dest: File) {
        val temp = File(dest.parentFile, "${dest.name}.tmp")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(temp).use { output -> input.copyTo(output, bufferSize = 256 * 1024) }
        } ?: error("تعذّر فتح ملف النموذج المختار.")
        if (dest.exists()) dest.delete()
        if (!temp.renameTo(dest)) {
            temp.copyTo(dest, overwrite = true)
            temp.delete()
        }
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

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024) String.format("%.2f GB", mb / 1024.0) else String.format("%.0f MB", mb)
    }
}
