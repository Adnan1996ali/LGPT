package com.ai.lgpt.me.context

import com.ai.lgpt.me.data.model.ChatMessage
import com.ai.lgpt.me.data.model.ChatSession
import com.ai.lgpt.me.data.model.ContextUsageSnapshot
import com.ai.lgpt.me.data.model.MessageRole

enum class CompactionDecision {
    NONE,
    SCHEDULE_AFTER_RESPONSE, // 70% .. 97.9%
    HALT_AND_COMPACT_NOW     // >= 98%
}

data class CompactionResult(
    val updatedSession: ChatSession,
    val previousTokens: Int,
    val newTokens: Int,
    val reasonAr: String
)

object TokenEstimator {
    fun estimate(text: String): Int {
        if (text.isBlank()) return 0
        val arabicChars = text.count { it in '\u0600'..'\u06FF' }
        val otherChars = text.length - arabicChars
        return ((arabicChars / 2.2) + (otherChars / 3.8)).toInt().coerceAtLeast(1)
    }

    fun estimateMessageTokens(message: ChatMessage): Int {
        val attachmentPenalty = if (!message.attachmentUri.isNullOrBlank()) 24 else 0
        return estimate(message.content) + estimate(message.thinkingTrace.orEmpty()) + attachmentPenalty + 6
    }

    fun estimateSessionTokens(session: ChatSession, transientRagContext: String = ""): Int {
        val summaryTokens = estimate(session.compressedContextSummary)
        val messagesTokens = session.messages.sumOf { estimateMessageTokens(it) }
        return summaryTokens + messagesTokens + estimate(transientRagContext)
    }
}

class ContextCompactionManager {
    fun evaluateDuringGeneration(
        usedTokens: Int,
        maxTokens: Int,
        softThreshold: Float,
        criticalThreshold: Float
    ): CompactionDecision {
        if (maxTokens <= 0) return CompactionDecision.NONE
        val ratio = usedTokens.toFloat() / maxTokens.toFloat()
        return when {
            ratio >= criticalThreshold -> CompactionDecision.HALT_AND_COMPACT_NOW
            ratio >= softThreshold -> CompactionDecision.SCHEDULE_AFTER_RESPONSE
            else -> CompactionDecision.NONE
        }
    }

    fun snapshot(
        session: ChatSession,
        maxTokens: Int,
        softThreshold: Float,
        criticalThreshold: Float,
        transientRagContext: String = ""
    ): ContextUsageSnapshot {
        val used = TokenEstimator.estimateSessionTokens(session, transientRagContext)
        val ratio = if (maxTokens <= 0) 0f else used.toFloat() / maxTokens.toFloat()
        return ContextUsageSnapshot(
            usedTokens = used,
            maxTokens = maxTokens,
            isSoftThresholdReached = ratio >= softThreshold,
            isCriticalThresholdReached = ratio >= criticalThreshold,
            compactionCount = session.compactionCount
        )
    }

    fun compactSession(
        session: ChatSession,
        maxTokens: Int,
        keepRawTailCount: Int = 2,
        triggerReasonAr: String
    ): CompactionResult {
        val previousTokens = TokenEstimator.estimateSessionTokens(session)
        if (session.messages.size <= keepRawTailCount) {
            return CompactionResult(session, previousTokens, previousTokens, "السياق قصير ولا توجد رسائل أقدم للضغط.")
        }

        val olderMessages = session.messages.dropLast(keepRawTailCount)
        val tailMessages = session.messages.takeLast(keepRawTailCount)

        val newDigest = olderMessages.joinToString(" | ") { msg ->
            val tag = when (msg.role) {
                MessageRole.USER -> "المستخدم"
                MessageRole.ASSISTANT -> "المساعد"
                MessageRole.SYSTEM -> "النظام"
                MessageRole.TOOL -> "أداة"
            }
            val body = msg.content.replace(Regex("\\s+"), " ").trim().take(180)
            "$tag: $body"
        }

        val merged = mergeCumulativeSummary(
            previousSummary = session.compressedContextSummary,
            newDigest = newDigest,
            maxSummaryTokens = (maxTokens * 0.20f).toInt().coerceAtLeast(180)
        )

        val updated = session.copy(
            messages = tailMessages,
            compressedContextSummary = merged,
            compactionCount = session.compactionCount + 1,
            updatedAtMs = System.currentTimeMillis()
        )
        return CompactionResult(updated, previousTokens, TokenEstimator.estimateSessionTokens(updated), triggerReasonAr)
    }

    private fun mergeCumulativeSummary(previousSummary: String, newDigest: String, maxSummaryTokens: Int): String {
        val combined = listOf(previousSummary.trim(), newDigest.trim()).filter { it.isNotBlank() }.joinToString(" || ")
        val maxChars = (maxSummaryTokens * 3).coerceAtLeast(240)
        return if (combined.length <= maxChars) combined
        else combined.take(maxChars / 3) + " ... " + combined.takeLast((maxChars * 2) / 3)
    }

    /**
     * Builds the conversation context to be passed to the model engine.
     * The engine is responsible for wrapping it in the model-specific chat template.
     */
    fun buildPromptWithCompactedContext(
        session: ChatSession,
        transientRagSnippet: String,
        deepThinking: Boolean
    ): String = buildString {
        if (session.compressedContextSummary.isNotBlank()) {
            appendLine("[سياق سابق مضغوط تراكمياً - عدد مرات الضغط: ${session.compactionCount}]")
            appendLine(session.compressedContextSummary.trim())
            appendLine()
        }
        if (transientRagSnippet.isNotBlank()) {
            appendLine("[مقاطع مسترجعة مؤقتاً من RAG المحلي (استخدمها فقط إذا كانت ذات صلة)]")
            appendLine(transientRagSnippet.trim())
            appendLine()
        }
        if (deepThinking) {
            appendLine("[تعليمات نمط الإجابة]")
            appendLine("فعّل التفكير العميق: حلّل السؤال، راجع السياق، ثم قدّم إجابة نهائية واضحة.")
            appendLine()
        }
        appendLine("[سجل المحادثة الحالي]")
        session.messages.forEach { msg ->
            val role = when (msg.role) {
                MessageRole.USER -> "المستخدم"
                MessageRole.ASSISTANT -> "المساعد"
                MessageRole.SYSTEM -> "النظام"
                MessageRole.TOOL -> "أداة"
            }
            val content = msg.content.trim()
            if (content.isNotBlank()) {
                appendLine("$role: $content")
            }
        }
    }.trim()
}
