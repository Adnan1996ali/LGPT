package com.ai.lgpt.me.engine

import com.ai.lgpt.me.data.model.ModelSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class GgufEngineAdapter : InferenceEngine {
    override val engineName: String = "GGUF (llama.cpp)"
    private val stopFlag = AtomicBoolean(false)
    @Volatile private var loadedPath: String = ""
    @Volatile private var loadedConfig: Triple<Int, Int, String>? = null

    override suspend fun loadModel(settings: ModelSettings): Result<Unit> = runCatching {
        val path = settings.resolvedLocalPath.trim()
        require(path.isNotBlank()) { "لم يتم تحديد مسار نموذج GGUF صالح." }
        require(!path.startsWith("content://", ignoreCase = true)) { "مسار content:// غير مدعوم مباشرة لمحرك GGUF. استخدم وضع النسخ لبيانات التطبيق أو اختر ملفاً بمسار محلي." }
        val f = File(path)
        require(f.exists() && f.isFile) { "ملف النموذج غير موجود: $path" }

        val key = Triple(settings.contextLength, settings.threads, path)
        if (loadedConfig == key && LlamaJniBridge.isNativeLoaded) {
            loadedPath = path
            return@runCatching
        }

        if (!LlamaJniBridge.isNativeLoaded) {
            throw IllegalStateException("لم يتم تحميل المكتبة الأصلية lgpt_native. تأكد من بناء NDK/CMake بنجاح.")
        }

        stopFlag.set(false)
        val ok = LlamaJniBridge.nativeLoadModel(path, settings.contextLength, settings.threads)
        check(ok) { "فشل تحميل نموذج GGUF عبر llama.cpp. تحقق من الملف أو إعدادات السياق/الخيوط." }
        loadedPath = path
        loadedConfig = key
    }

    override fun generateStream(request: GenerationRequest): Flow<String> = flow {
        stopFlag.set(false)

        if (!LlamaJniBridge.isNativeLoaded) {
            emit("تعذر تحميل المكتبة الأصلية lgpt_native. لا يمكن تشغيل نموذج GGUF على هذا البناء.")
            return@flow
        }

        val modelPath = request.settings.resolvedLocalPath.trim()
        if (modelPath.isBlank() || modelPath.startsWith("content://", ignoreCase = true) || !File(modelPath).exists()) {
            emit("النموذج غير محمّل أو المسار غير صالح. افتح الإعدادات واختر نموذج GGUF محلياً (ويُفضّل وضع النسخ لبيانات التطبيق).")
            return@flow
        }

        val key = Triple(request.settings.contextLength, request.settings.threads, modelPath)
        if (loadedConfig != key) {
            val ok = LlamaJniBridge.nativeLoadModel(modelPath, request.settings.contextLength, request.settings.threads)
            if (!ok) {
                emit("فشل تحميل نموذج GGUF قبل بدء التوليد.")
                return@flow
            }
            loadedConfig = key
            loadedPath = modelPath
        }

        val prompt = buildPrompt(request)
        val started = LlamaJniBridge.nativeBeginGeneration(
            prompt,
            request.settings.temperature,
            request.settings.topP,
            request.settings.repeatPenalty
        )
        if (!started) {
            emit("فشل تهيئة جلسة التوليد (Tokenization/Decode). جرّب تقليل طول السياق أو التأكد من توافق النموذج.")
            return@flow
        }

        val maxTokens = estimateMaxTokens(request)
        var produced = 0
        var emittedChars = 0
        try {
            while (!stopFlag.get() && !LlamaJniBridge.nativeIsStopRequested()) {
                if (produced >= maxTokens) break
                val piece = LlamaJniBridge.nativeNextToken()
                if (piece.isEmpty()) break
                emit(piece)
                emittedChars += piece.length
                produced += 1
                // Soft guard to avoid runaway output on malformed prompts/models.
                if (emittedChars > request.settings.contextLength * 12) break
            }
        } finally {
            LlamaJniBridge.nativeEndGeneration()
        }
    }.flowOn(Dispatchers.Default)

    override fun stopGeneration() {
        stopFlag.set(true)
        if (LlamaJniBridge.isNativeLoaded) LlamaJniBridge.nativeRequestStop()
    }

    override fun unloadModel() {
        stopFlag.set(true)
        if (LlamaJniBridge.isNativeLoaded) {
            LlamaJniBridge.nativeRequestStop()
            LlamaJniBridge.nativeUnloadModel()
        }
        loadedPath = ""
        loadedConfig = null
    }

    private fun estimateMaxTokens(request: GenerationRequest): Int {
        // Conservative cap to preserve room for prompt + stability on mobile.
        val ctx = request.settings.contextLength.coerceAtLeast(512)
        val reserveForPrompt = (ctx * 0.35f).roundToInt().coerceAtLeast(128)
        val available = (ctx - reserveForPrompt).coerceIn(64, 1024)
        return if (request.deepThinking) available else minOf(available, 512)
    }

    private fun buildPrompt(request: GenerationRequest): String {
        val deepInstruction = if (request.deepThinking) {
            "فكّر بعمق وبخطوات واضحة قبل الإجابة النهائية، ثم قدّم الإجابة النهائية بشكل منظم."
        } else {
            "أجب بشكل مباشر وواضح ومختصر عندما يكون ذلك مناسباً."
        }
        val imageNote = if (!request.imageAttachmentUri.isNullOrBlank()) {
            "\nملاحظة: أرفق المستخدم صورة، لكن هذا المحرك النصي الحالي لا يحلل محتوى الصورة مباشرة."
        } else ""
        return buildString {
            append("<|im_start|>system\n")
            append("أنت مساعد محلي يعمل داخل تطبيق LGPT على جهاز المستخدم. ")
            append("اعمل دون اتصال واعتمد على السياق المقدم لك. ")
            append(deepInstruction)
            append(imageNote)
            append("\n<|im_end|>\n")
            append("<|im_start|>user\n")
            append(request.prompt.trim())
            append("\n<|im_end|>\n")
            append("<|im_start|>assistant\n")
            if (request.deepThinking) {
                append("<think>\n")
            }
        }
    }
}
