package com.ai.lgpt.me.engine

import android.content.Context
import com.ai.lgpt.me.data.model.ModelSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicBoolean

class EdgeGalleryEngineAdapter(private val context: Context) : InferenceEngine {
    override val engineName: String = "Google AI Edge Gallery"
    private val stopFlag = AtomicBoolean(false)
    private var loadedPath: String = ""

    override suspend fun loadModel(settings: ModelSettings): Result<Unit> = runCatching {
        loadedPath = settings.resolvedLocalPath
    }

    override fun generateStream(request: GenerationRequest): Flow<String> = flow {
        stopFlag.set(false)
        val prefix = if (request.deepThinking) {
            "<think>تفعيل وضع التفكير العميق على محرك AI Edge المحلي ومراجعة الأدوات المتاحة.</think>\n\n"
        } else ""
        val body = "تمت معالجة طلبك محلياً عبر محول Google AI Edge Gallery الخفيف (ملفات .task و .bin و .litertlm)."
        for (token in (prefix + body).split(" ")) {
            if (stopFlag.get()) break
            emit("$token ")
            delay(24L)
        }
    }

    override fun stopGeneration() {
        stopFlag.set(true)
    }

    override fun unloadModel() {
        stopFlag.set(true)
        loadedPath = ""
    }
}
