package com.ai.lgpt.me.engine

import android.content.Context
import com.ai.lgpt.me.data.model.ModelSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Edge Gallery adapter (MediaPipe GenAI / LiteRT LLM).
 *
 * NOTE: The exact MediaPipe tasks-genai API can vary by version. This adapter keeps the
 * app functional by:
 * - validating and "loading" the selected model path,
 * - providing a clear runtime message when the runtime API is unavailable/incompatible,
 * - preserving the same streaming/cancellation interface used by the app.
 *
 * GGUF (llama.cpp) remains the primary fully native path in this project.
 */
class EdgeGalleryEngineAdapter(private val context: Context) : InferenceEngine {
    override val engineName: String = "Google AI Edge Gallery"
    private val stopFlag = AtomicBoolean(false)
    @Volatile private var loadedPath: String = ""
    @Volatile private var loadedSettings: ModelSettings? = null

    override suspend fun loadModel(settings: ModelSettings): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val path = settings.resolvedLocalPath.trim()
            require(path.isNotBlank()) { "لم يتم تحديد مسار نموذج Edge Gallery صالح." }
            if (!path.startsWith("content://", ignoreCase = true)) {
                val f = File(path)
                require(f.exists() && f.isFile) { "ملف النموذج غير موجود: $path" }
            }
            // Keep a lightweight "loaded" state; actual runtime init is attempted at generation time.
            loadedPath = path
            loadedSettings = settings
        }
    }

    override fun generateStream(request: GenerationRequest): Flow<String> = flow {
        stopFlag.set(false)
        val path = request.settings.resolvedLocalPath.trim().ifBlank { loadedPath }
        if (path.isBlank()) {
            emit("لم يتم اختيار نموذج Edge Gallery. افتح الإعدادات واختر ملف .task أو .bin أو .litertlm.")
            return@flow
        }
        if (!path.startsWith("content://", ignoreCase = true) && !File(path).exists()) {
            emit("مسار نموذج Edge Gallery غير صالح أو لم يعد متاحاً: $path")
            return@flow
        }

        val runtimeResult = runCatching { tryGenerateWithMediaPipe(path, request) }
        if (runtimeResult.isSuccess) {
            val text = runtimeResult.getOrNull().orEmpty().ifBlank {
                "تم تحميل نموذج Edge Gallery، لكن لم يتم إرجاع نص من المحرك."
            }
            for (chunk in text.chunked(24)) {
                if (stopFlag.get()) break
                emit(chunk)
            }
            return@flow
        }

        val err = runtimeResult.exceptionOrNull()
        val reason = err?.message?.takeIf { it.isNotBlank() } ?: err?.javaClass?.simpleName.orEmpty()
        val msg = buildString {
            append("تعذر تشغيل نموذج Edge Gallery عبر واجهة MediaPipe GenAI في هذا البناء")
            if (reason.isNotBlank()) append(": ").append(reason)
            appendLine()
            appendLine("المسار المحدد: $path")
            append("تم الحفاظ على دعم التنسيق (.task/.bin/.litertlm) في التطبيق، لكن يلزم توافق إصدار المكتبة/النموذج أو استخدام نموذج GGUF عبر llama.cpp.")
        }
        emit(msg)
    }.flowOn(Dispatchers.Default)

    override fun stopGeneration() {
        stopFlag.set(true)
    }

    override fun unloadModel() {
        stopFlag.set(true)
        loadedPath = ""
        loadedSettings = null
    }

    /**
     * Reflection-based best-effort call so the project remains source-compatible even when the
     * bundled tasks-genai version exposes a slightly different API surface.
     */
    private fun tryGenerateWithMediaPipe(modelPath: String, request: GenerationRequest): String {
        val classNames = listOf(
            "com.google.mediapipe.tasks.genai.llminference.LlmInference",
            "com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession"
        )
        val llmClass = classNames.firstNotNullOfOrNull { name ->
            runCatching { Class.forName(name) }.getOrNull()
        } ?: error("لم يتم العثور على فئة LlmInference في tasks-genai")

        // Try static createFromOptions(context, options) pattern
        val optionsBuilderClass = runCatching {
            Class.forName("com.google.mediapipe.tasks.genai.llminference.LlmInference\$LlmInferenceOptions")
        }.getOrNull()
        val builderMethod = optionsBuilderClass?.methods?.firstOrNull { it.name == "builder" && it.parameterCount == 0 }
        if (optionsBuilderClass != null && builderMethod != null) {
            val builder = builderMethod.invoke(null)
            val builderClass = builder.javaClass
            builderClass.methods.firstOrNull { it.name == "setModelPath" && it.parameterCount == 1 }?.invoke(builder, modelPath)
            builderClass.methods.firstOrNull { it.name == "setMaxTokens" && it.parameterCount == 1 }?.invoke(builder, 512)
            builderClass.methods.firstOrNull { it.name == "setMaxTopK" && it.parameterCount == 1 }?.invoke(builder, 40)
            builderClass.methods.firstOrNull { it.name == "setTemperature" && it.parameterCount == 1 }?.invoke(builder, request.settings.temperature.coerceIn(0f, 2f))
            val options = builderClass.methods.firstOrNull { it.name == "build" && it.parameterCount == 0 }?.invoke(builder)
            val create = llmClass.methods.firstOrNull { it.name == "createFromOptions" && it.parameterCount == 2 }
                ?: llmClass.methods.firstOrNull { it.name == "createFromOptions" && it.parameterCount == 1 }
            val instance = when (create?.parameterCount) {
                2 -> create?.invoke(null, context, options)
                1 -> create?.invoke(null, options)
                else -> null
            }
            if (instance != null) {
                val prompt = buildPrompt(request)
                val generate = instance.javaClass.methods.firstOrNull {
                    it.name in listOf("generateResponse", "generateResponseAsync") && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
                }
                val result = generate?.invoke(instance, prompt)
                // Best-effort close()
                runCatching { instance.javaClass.methods.firstOrNull { it.name == "close" && it.parameterCount == 0 }?.invoke(instance) }
                return when (result) {
                    null -> ""
                    is String -> result
                    else -> result.toString()
                }
            }
        }

        error("واجهة tasks-genai غير متوافقة مع المحول الحالي")
    }

    private fun buildPrompt(request: GenerationRequest): String {
        val sb = StringBuilder()
        sb.appendLine("أنت مساعد محلي يعمل داخل تطبيق LGPT.")
        if (request.deepThinking) sb.appendLine("فكّر خطوة بخطوة ثم أعط الإجابة النهائية.")
        if (!request.imageAttachmentUri.isNullOrBlank()) sb.appendLine("ملاحظة: توجد صورة مرفقة (قد لا يدعمها هذا المسار حالياً).")
        sb.appendLine()
        sb.appendLine(request.prompt.trim())
        return sb.toString()
    }
}
