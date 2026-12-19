package com.ai.lgpt.me.engine

import android.content.Context
import com.ai.lgpt.me.data.model.ModelFormat
import com.ai.lgpt.me.data.model.ModelSettings

class LocalInferenceRouter(context: Context) {
    private val ggufEngine = GgufEngineAdapter()
    private val edgeEngine = EdgeGalleryEngineAdapter(context)
    private var activeEngine: InferenceEngine = ggufEngine

    fun selectEngine(format: ModelFormat): InferenceEngine {
        activeEngine = when (format) {
            ModelFormat.EDGE_GALLERY_TASK -> edgeEngine
            ModelFormat.GGUF, ModelFormat.UNKNOWN -> ggufEngine
        }
        return activeEngine
    }

    suspend fun load(settings: ModelSettings): Result<InferenceEngine> =
        selectEngine(settings.modelFormat).loadModel(settings).map { activeEngine }

    fun stopAll() {
        ggufEngine.stopGeneration()
        edgeEngine.stopGeneration()
    }
}
