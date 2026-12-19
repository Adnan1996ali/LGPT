package com.ai.lgpt.me.engine

object LlamaJniBridge {
    init {
        System.loadLibrary("lgpt_native")
    }

    external fun nativeLoadModel(modelPath: String, contextLength: Int, threads: Int): Boolean
    external fun nativeGenerate(prompt: String, maxTokens: Int): String
    external fun nativeRequestStop()
    external fun nativeIsStopRequested(): Boolean
    external fun nativeResetStop()
    external fun nativeUnloadModel()
}
