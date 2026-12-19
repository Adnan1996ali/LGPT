package com.ai.lgpt.me.rag

import android.content.Context
import com.ai.lgpt.me.data.model.RagCollection
import com.ai.lgpt.me.data.model.RagDocument
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.sqrt

data class RagMatch(
    val collectionName: String,
    val documentTitle: String,
    val excerpt: String,
    val score: Double
)

class LocalRagEngine(context: Context) {
    private val gson = Gson()
    private val storeFile = File(context.filesDir, "lgpt_rag_collections.json")
    private var collections: MutableList<RagCollection> = mutableListOf()

    init { loadFromDisk() }

    fun getCollections(): List<RagCollection> = collections.toList()

    fun toggleCollection(collectionId: String, enabled: Boolean) {
        val idx = collections.indexOfFirst { it.id == collectionId }
        if (idx >= 0) {
            collections[idx] = collections[idx].copy(enabled = enabled)
            saveToDisk()
        }
    }

    fun addDocument(collectionId: String, title: String, content: String) {
        val idx = collections.indexOfFirst { it.id == collectionId }
        if (idx >= 0) {
            val col = collections[idx]
            collections[idx] = col.copy(documents = col.documents + RagDocument(title = title.trim(), content = content.trim()))
            saveToDisk()
        }
    }

    suspend fun retrieve(query: String, topK: Int = 3): List<RagMatch> = withContext(Dispatchers.Default) {
        val qVec = tokenize(query)
        if (qVec.isEmpty()) return@withContext emptyList()
        val results = mutableListOf<RagMatch>()
        collections.filter { it.enabled }.forEach { col ->
            col.documents.forEach { doc ->
                val norm = doc.content.replace(Regex("\\s+"), " ").trim()
                val chunks = if (norm.length <= 260) listOf(norm) else norm.chunked(260)
                chunks.forEach { chunk ->
                    val score = cosine(qVec, tokenize(chunk))
                    if (score >= 0.12) results.add(RagMatch(col.name, doc.title, chunk, score))
                }
            }
        }
        results.sortedByDescending { it.score }.take(topK)
    }

    private fun tokenize(text: String): Map<String, Double> {
        val stops = setOf("في", "من", "على", "إلى", "عن", "مع", "هذا", "هذه", "ما", "هو", "هي", "and", "the", "of", "to")
        val freq = mutableMapOf<String, Double>()
        text.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 && it !in stops }
            .forEach { freq[it] = (freq[it] ?: 0.0) + 1.0 }
        return freq
    }

    private fun cosine(a: Map<String, Double>, b: Map<String, Double>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var dot = 0.0; var magA = 0.0; var magB = 0.0
        for ((k, v) in a) { magA += v * v; b[k]?.let { dot += v * it } }
        for (v in b.values) magB += v * v
        val d = sqrt(magA) * sqrt(magB)
        return if (d == 0.0) 0.0 else dot / d
    }

    private fun loadFromDisk() {
        if (!storeFile.exists()) {
            collections = mutableListOf(
                RagCollection(
                    name = "المعلومات الشخصية",
                    description = "تفضيلاتك وأسلوب العمل والملاحظات الدائمة",
                    enabled = true,
                    documents = listOf(RagDocument(title = "ملف تعريفي", content = "أفضّل الإجابات العربية المختصرة والمنظمة والعمل المحلي الكامل."))
                ),
                RagCollection(name = "بيانات العمل", description = "المشاريع والمستندات المرجعية العملية", enabled = true),
                RagCollection(name = "ملاحظات وملفات مرجعية", description = "ملخصات سريعة قابلة للتفعيل والتعطيل", enabled = false)
            )
            saveToDisk()
            return
        }
        runCatching {
            val type = object : TypeToken<MutableList<RagCollection>>() {}.type
            collections = gson.fromJson(storeFile.readText(), type) ?: mutableListOf()
        }
    }

    private fun saveToDisk() {
        runCatching { storeFile.writeText(gson.toJson(collections)) }
    }
}
