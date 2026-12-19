package com.ai.lgpt.me.engine

import com.ai.lgpt.me.data.model.ModelSettings
import kotlinx.coroutines.flow.Flow

data class GenerationRequest(
    val prompt: String,
    val deepThinking: Boolean,
    val imageAttachmentUri: String? = null,
    val settings: ModelSettings
)

interface InferenceEngine {
    val engineName: String
    suspend fun loadModel(settings: ModelSettings): Result<Unit>
    fun generateStream(request: GenerationRequest): Flow<String>
    fun stopGeneration()
    fun unloadModel()
}
