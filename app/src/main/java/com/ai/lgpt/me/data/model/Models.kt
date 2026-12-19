package com.ai.lgpt.me.data.model

import java.util.UUID

enum class AppThemeMode(val labelAr: String) {
    SYSTEM("تلقائي"),
    DARK("داكن"),
    LIGHT("فاتح")
}

enum class StorageMode(val labelAr: String) {
    AUTO("تلقائي"),
    COPY_TO_APP_DATA("نسخ لبيانات التطبيق"),
    RUN_FROM_PATH("تشغيل من المسار")
}

enum class ModelFormat(val labelAr: String) {
    GGUF("GGUF (llama.cpp)"),
    EDGE_GALLERY_TASK("AI Edge Gallery (.task / .bin / .litertlm)"),
    UNKNOWN("غير معروف")
}

enum class MessageRole { SYSTEM, USER, ASSISTANT, TOOL }

data class ToolInvocationRecord(
    val id: String = UUID.randomUUID().toString(),
    val toolName: String,
    val argumentsJson: String,
    val resultSummary: String,
    val rawResult: String,
    val isSuccess: Boolean = true,
    val durationMs: Long = 0L
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val content: String,
    val thinkingTrace: String? = null,
    val attachmentUri: String? = null,
    val toolCalls: List<ToolInvocationRecord> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis(),
    val wasHaltedAtCriticalThreshold: Boolean = false
)

data class ChatSession(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "محادثة جديدة",
    val messages: List<ChatMessage> = emptyList(),
    val compressedContextSummary: String = "",
    val compactionCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class ModelSettings(
    val modelUri: String = "",
    val modelDisplayName: String = "لم يتم اختيار نموذج",
    val resolvedLocalPath: String = "",
    val modelFormat: ModelFormat = ModelFormat.UNKNOWN,
    val storageMode: StorageMode = StorageMode.AUTO,
    val contextLength: Int = 4096,
    val threads: Int = 4,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val repeatPenalty: Float = 1.1f,
    val softCompactionThreshold: Float = 0.70f,
    val criticalCompactionThreshold: Float = 0.98f,
    val enabledTools: Set<String> = setOf("rag_search", "local_calculator", "local_clock")
)

data class AppSettings(
    val modelSettings: ModelSettings = ModelSettings(),
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val showContextMeter: Boolean = true,
    val showCompactionNotifications: Boolean = true
)

data class RagDocument(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val content: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class RagCollection(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String,
    val enabled: Boolean = true,
    val documents: List<RagDocument> = emptyList()
)

data class ContextUsageSnapshot(
    val usedTokens: Int = 0,
    val maxTokens: Int = 4096,
    val isSoftThresholdReached: Boolean = false,
    val isCriticalThresholdReached: Boolean = false,
    val compactionCount: Int = 0
) {
    val ratio: Float
        get() = if (maxTokens <= 0) 0f else (usedTokens.toFloat() / maxTokens.toFloat()).coerceIn(0f, 1f)
    val percent: Int
        get() = (ratio * 100f).toInt()
}
