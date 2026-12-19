package com.ai.lgpt.me.context

import com.ai.lgpt.me.data.model.ChatMessage
import com.ai.lgpt.me.data.model.ChatSession
import com.ai.lgpt.me.data.model.ContextUsageSnapshot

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

    fun estimateSessionTokens(session: ChatSession, transientRagContext: String = ""): Int {
        val summaryTokens = estimate(session.compressedContextSummary)
        val messagesTokens = session.messages.sumOf { estimate(it.content) + estimate(it.thinkingTrace.orEmpty()) + 6 }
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
            val tag = if (msg.role.name == "USER") "م" else "ن"
            "$tag: ${msg.content.replace(Regex("\\s+"), " ").trim().take(140)}"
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

    fun buildPromptWithCompactedContext(
        session: ChatSession,
        transientRagSnippet: String,
        deepThinking: Boolean
    ): String = buildString {
        appendLine("[تعليمات النظام]")
        appendLine("أنت مساعد ذكاء اصطناعي محلي سريع ودقيق يعمل ضمن تطبيق LGPT.")
        if (deepThinking) appendLine("فكّر بعمق وبخطوات واضحة قبل تقديم الإجابة النهائية.")
        if (session.compressedContextSummary.isNotBlank()) {
            appendLine("\n[سياق سابق مضغوط تراكمياً (#${session.compactionCount})]")
            appendLine(session.compressedContextSummary)
        }
        if (transientRagSnippet.isNotBlank()) {
            appendLine("\n[مقاطع مسترجعة مؤقتاً من RAG]")
            appendLine(transientRagSnippet)
        }
        appendLine("\n[الرسائل الأخيرة]")
        session.messages.forEach { appendLine("${it.role.name}: ${it.content}") }
    }
}
