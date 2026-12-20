package com.ai.lgpt.me.engine

object LlamaJniBridge {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("lgpt_native")
        true
    }.getOrDefault(false)

    external fun nativeLoadModel(modelPath: String, contextLength: Int, threads: Int): Boolean
    external fun nativeBeginGeneration(prompt: String, temperature: Float, topP: Float, repeatPenalty: Float): Boolean
    external fun nativeNextToken(): String
    external fun nativeEndGeneration()
    external fun nativeGenerate(prompt: String, maxTokens: Int): String
    external fun nativeRequestStop()
    external fun nativeIsStopRequested(): Boolean
    external fun nativeResetStop()
    external fun nativeUnloadModel()
}
