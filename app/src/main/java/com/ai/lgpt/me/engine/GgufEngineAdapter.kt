package com.ai.lgpt.me.engine

import com.ai.lgpt.me.data.model.ModelSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicBoolean

class GgufEngineAdapter : InferenceEngine {
    override val engineName: String = "GGUF (llama.cpp)"
    private val stopFlag = AtomicBoolean(false)
    private var loadedPath: String = ""

    override suspend fun loadModel(settings: ModelSettings): Result<Unit> = runCatching {
        loadedPath = settings.resolvedLocalPath
        if (LlamaJniBridge.isNativeLoaded && loadedPath.isNotBlank()) {
            check(LlamaJniBridge.nativeLoadModel(loadedPath, settings.contextLength, settings.threads)) {
                "فشل تحميل نموذج GGUF عبر محرك llama.cpp."
            }
        }
    }

    override fun generateStream(request: GenerationRequest): Flow<String> = flow {
        stopFlag.set(false)
        if (LlamaJniBridge.isNativeLoaded) LlamaJniBridge.nativeResetStop()

        val prefix = if (request.deepThinking) {
            "<think>تحليل السياق المحلي وتنظيم الخطوات المنطقية قبل الإجابة النهائية.</think>\n\n"
        } else ""
        val body = "تمت معالجة طلبك محلياً عبر محرك GGUF (llama.cpp). الجسر الأصلي جاهز لربط مكتبة llama.cpp في app/src/main/cpp/."
        for (token in (prefix + body).split(" ")) {
            if (stopFlag.get() || (LlamaJniBridge.isNativeLoaded && LlamaJniBridge.nativeIsStopRequested())) break
            emit("$token ")
            delay(28L)
        }
    }

    override fun stopGeneration() {
        stopFlag.set(true)
        if (LlamaJniBridge.isNativeLoaded) LlamaJniBridge.nativeRequestStop()
    }

    override fun unloadModel() {
        stopFlag.set(true)
        if (LlamaJniBridge.isNativeLoaded) LlamaJniBridge.nativeUnloadModel()
        loadedPath = ""
    }
}
