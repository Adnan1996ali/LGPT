package com.ai.lgpt.me.tools

import com.ai.lgpt.me.data.model.ToolInvocationRecord
import com.ai.lgpt.me.rag.LocalRagEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ToolDescriptor(
    val id: String,
    val displayNameAr: String,
    val descriptionAr: String,
    val jsonSchema: String,
    val isWebTool: Boolean = false
)

interface LgptToolAdapter {
    val descriptor: ToolDescriptor
    suspend fun execute(args: Map<String, String>): ToolInvocationRecord
}

class ToolRegistry {
    private val tools = linkedMapOf<String, LgptToolAdapter>()

    fun registerAll(list: List<LgptToolAdapter>) {
        list.forEach { tools[it.descriptor.id] = it }
    }

    fun getEnabledDescriptors(enabledIds: Set<String>, includeWebSearch: Boolean): List<ToolDescriptor> =
        tools.values.map { it.descriptor }.filter { if (it.isWebTool) includeWebSearch else it.id in enabledIds }

    suspend fun invoke(toolId: String, args: Map<String, String>): ToolInvocationRecord {
        val tool = tools[toolId] ?: return ToolInvocationRecord(
            toolName = toolId,
            argumentsJson = args.toString(),
            resultSummary = "الأداة غير مسجّلة.",
            rawResult = "Tool not found: $toolId",
            isSuccess = false
        )
        val start = System.currentTimeMillis()
        val result = runCatching { tool.execute(args) }.getOrElse { err ->
            ToolInvocationRecord(
                toolName = tool.descriptor.displayNameAr,
                argumentsJson = args.toString(),
                resultSummary = "تعذّر تنفيذ الأداة: ${err.message}",
                rawResult = err.stackTraceToString(),
                isSuccess = false
            )
        }
        return result.copy(durationMs = System.currentTimeMillis() - start)
    }
}

object DefaultTools {
    fun createAll(ragEngine: LocalRagEngine): List<LgptToolAdapter> = listOf(
        RagSearchTool(ragEngine),
        LocalClockTool(),
        LocalCalculatorTool(),
        OptionalWebSearchTool()
    )
}

private class RagSearchTool(private val ragEngine: LocalRagEngine) : LgptToolAdapter {
    override val descriptor = ToolDescriptor(
        id = "rag_search",
        displayNameAr = "استرجاع RAG المحلي",
        descriptionAr = "البحث في مجموعات المعرفة المحلية المفعّلة واسترجاع المقاطع ذات الصلة فقط.",
        jsonSchema = "{\"name\":\"rag_search\",\"parameters\":{\"query\":\"string\"}}"
    )

    override suspend fun execute(args: Map<String, String>): ToolInvocationRecord {
        val query = args["query"].orEmpty()
        val matches = ragEngine.retrieve(query, topK = 3)
        val summary = if (matches.isEmpty()) "لا توجد مقاطع مطابقة في مجموعات RAG المفعّلة."
        else "تم استرجاع ${matches.size} مقطع/مقاطع ذات صلة."
        val raw = matches.joinToString("\n---\n") {
            "[${it.collectionName} / ${it.documentTitle}] (${String.format(Locale.US, "%.2f", it.score)})\n${it.excerpt}"
        }
        return ToolInvocationRecord(toolName = descriptor.displayNameAr, argumentsJson = "{\"query\":\"$query\"}", resultSummary = summary, rawResult = raw)
    }
}

private class LocalClockTool : LgptToolAdapter {
    override val descriptor = ToolDescriptor(
        id = "local_clock",
        displayNameAr = "الوقت والتاريخ المحلي",
        descriptionAr = "جلب الوقت والتاريخ الحاليين من الجهاز دون إنترنت.",
        jsonSchema = "{\"name\":\"local_clock\",\"parameters\":{}}"
    )

    override suspend fun execute(args: Map<String, String>): ToolInvocationRecord {
        val formatted = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        return ToolInvocationRecord(toolName = descriptor.displayNameAr, argumentsJson = "{}", resultSummary = formatted, rawResult = formatted)
    }
}

private class LocalCalculatorTool : LgptToolAdapter {
    override val descriptor = ToolDescriptor(
        id = "local_calculator",
        displayNameAr = "الحاسبة المحلية",
        descriptionAr = "تنفيذ عمليات حسابية بسيطة محلياً.",
        jsonSchema = "{\"name\":\"local_calculator\",\"parameters\":{\"expression\":\"string\"}}"
    )

    override suspend fun execute(args: Map<String, String>): ToolInvocationRecord {
        val expr = args["expression"].orEmpty().trim()
        if (expr.isBlank()) {
            return ToolInvocationRecord(
                toolName = descriptor.displayNameAr,
                argumentsJson = "{\"expression\":\"$expr\"}",
                resultSummary = "لم يتم تقديم تعبير حسابي.",
                rawResult = "EMPTY_EXPRESSION",
                isSuccess = false
            )
        }
        val result = runCatching { SafeExpressionEvaluator.evaluate(expr) }
        return result.fold(
            onSuccess = { value ->
                val text = if (value == value.toLong().toDouble() && value.isFinite()) value.toLong().toString() else String.format(Locale.US, "%.6f", value)
                ToolInvocationRecord(
                    toolName = descriptor.displayNameAr,
                    argumentsJson = "{\"expression\":\"$expr\"}",
                    resultSummary = "$expr = $text",
                    rawResult = text
                )
            },
            onFailure = { err ->
                ToolInvocationRecord(
                    toolName = descriptor.displayNameAr,
                    argumentsJson = "{\"expression\":\"$expr\"}",
                    resultSummary = "تعذّر حساب التعبير: ${err.message ?: "خطأ في الصياغة"}",
                    rawResult = "EVAL_ERROR",
                    isSuccess = false
                )
            }
        )
    }
}

private object SafeExpressionEvaluator {
    fun evaluate(input: String): Double {
        val cleaned = input
            .replace('×', '*')
            .replace('÷', '/')
            .replace('−', '-')
            .replace('٫', '.')
            .replace('،', '.')
            .replace(Regex("\\s+"), "")
        require(cleaned.length in 1..200) { "التعبير طويل أو فارغ" }
        require(cleaned.all { it.isDigit() || it in "+-*/()." }) { "التعبير يحتوي رموزاً غير مسموحة" }

        val parser = ExpressionParser(cleaned)
        val result = parser.parseSum()
        require(parser.finished) { "يوجد نص زائد في نهاية التعبير" }
        require(result.isFinite()) { "نتيجة غير صالحة" }
        return result
    }

    private class ExpressionParser(private val text: String) {
        var pos: Int = 0
            private set

        val finished: Boolean
            get() {
                skipWs()
                return pos == text.length
            }

        private fun peek(): Char? = text.getOrNull(pos)

        private fun skipWs() {
            while (peek()?.isWhitespace() == true) pos++
        }

        fun parseSum(): Double {
            var value = parseProduct()
            while (true) {
                skipWs()
                when (peek()) {
                    '+' -> { pos++; value += parseProduct() }
                    '-' -> { pos++; value -= parseProduct() }
                    else -> return value
                }
            }
        }

        private fun parseProduct(): Double {
            var value = parsePrimary()
            while (true) {
                skipWs()
                when (peek()) {
                    '*' -> { pos++; value *= parsePrimary() }
                    '/' -> {
                        pos++
                        val d = parsePrimary()
                        require(d != 0.0) { "القسمة على صفر" }
                        value /= d
                    }
                    else -> return value
                }
            }
        }

        private fun parsePrimary(): Double {
            skipWs()
            when (val c = peek()) {
                '(' -> {
                    pos++
                    val v = parseSum()
                    skipWs()
                    require(peek() == ')') { "قوس غير مغلق" }
                    pos++
                    return v
                }
                '+', '-' -> {
                    pos++
                    val v = parsePrimary()
                    return if (c == '-') -v else v
                }
                else -> {
                    val start = pos
                    while (peek()?.let { it.isDigit() || it == '.' } == true) pos++
                    require(pos > start) { "رقم غير صالح" }
                    return text.substring(start, pos).toDoubleOrNull() ?: error("رقم غير صالح")
                }
            }
        }
    }
}

private class OptionalWebSearchTool : LgptToolAdapter {
    override val descriptor = ToolDescriptor(
        id = "web_search",
        displayNameAr = "البحث عبر الإنترنت (اختياري)",
        descriptionAr = "أداة منفصلة لا تعمل إلا عند تفعيل زر البحث من شريط الأدوات.",
        jsonSchema = "{\"name\":\"web_search\",\"parameters\":{\"query\":\"string\"}}",
        isWebTool = true
    )

    override suspend fun execute(args: Map<String, String>): ToolInvocationRecord {
        val query = args["query"].orEmpty()
        return ToolInvocationRecord(
            toolName = descriptor.displayNameAr,
            argumentsJson = "{\"query\":\"$query\"}",
            resultSummary = "أداة البحث الخارجي مفعّلة للاستعلام: $query",
            rawResult = "Connect your preferred search API here when online mode is toggled on."
        )
    }
}
