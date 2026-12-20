package com.ai.lgpt.me.ui.viewmodel

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ai.lgpt.me.LgptApplication
import com.ai.lgpt.me.context.CompactionDecision
import com.ai.lgpt.me.context.ContextCompactionManager
import com.ai.lgpt.me.context.TokenEstimator
import com.ai.lgpt.me.data.model.AppSettings
import com.ai.lgpt.me.data.model.ChatMessage
import com.ai.lgpt.me.data.model.ChatSession
import com.ai.lgpt.me.data.model.ContextUsageSnapshot
import com.ai.lgpt.me.data.model.MessageRole
import com.ai.lgpt.me.data.model.ModelFormat
import com.ai.lgpt.me.data.model.RagCollection
import com.ai.lgpt.me.data.model.ToolInvocationRecord
import com.ai.lgpt.me.engine.GenerationRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ChatUiState(
    val sessions: List<ChatSession> = emptyList(),
    val activeSessionId: String = "",
    val searchQuery: String = "",
    val inputText: String = "",
    val deepThinkingEnabled: Boolean = false,
    val webSearchEnabled: Boolean = false,
    val attachedImageUri: String? = null,
    val isGenerating: Boolean = false,
    val isModelLoading: Boolean = false,
    val isModelReady: Boolean = false,
    val modelLoadError: String? = null,
    val showSettings: Boolean = false,
    val settings: AppSettings = AppSettings(),
    val contextUsage: ContextUsageSnapshot = ContextUsageSnapshot(),
    val compactionNotice: String? = null,
    val storageNotice: String? = null,
    val ragCollections: List<RagCollection> = emptyList()
) {
    val activeSession: ChatSession? get() = sessions.firstOrNull { it.id == activeSessionId }
    val filteredSessions: List<ChatSession>
        get() = if (searchQuery.isBlank()) sessions else sessions.filter { it.title.contains(searchQuery, ignoreCase = true) }
}

class ChatViewModel(private val app: LgptApplication) : ViewModel() {
    private val compactionManager = ContextCompactionManager()
    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()
    private var generationJob: Job? = null
    private var lastLoadedModelKey: String? = null

    init {
        viewModelScope.launch {
            val loaded = app.chatRepository.loadSessions()
            _uiState.update {
                it.copy(
                    sessions = loaded,
                    activeSessionId = loaded.firstOrNull()?.id.orEmpty(),
                    ragCollections = app.ragEngine.getCollections()
                )
            }
            refreshContextUsage()
        }
        viewModelScope.launch {
            app.settingsRepository.settingsFlow.collect { s ->
                val old = _uiState.value.settings
                _uiState.update { it.copy(settings = s) }
                refreshContextUsage()
                maybeAutoloadModel(old, s)
            }
        }
    }

    fun onInputChange(text: String) = _uiState.update { it.copy(inputText = text) }
    fun onSearchQueryChange(query: String) = _uiState.update { it.copy(searchQuery = query) }
    fun toggleDeepThinking() = _uiState.update { it.copy(deepThinkingEnabled = !it.deepThinkingEnabled) }
    fun toggleWebSearch() = _uiState.update { it.copy(webSearchEnabled = !it.webSearchEnabled) }
    fun attachImage(uri: Uri?) = _uiState.update { it.copy(attachedImageUri = uri?.toString()) }
    fun openSettings(show: Boolean) = _uiState.update { it.copy(showSettings = show) }
    fun dismissCompactionNotice() = _uiState.update { it.copy(compactionNotice = null) }
    fun dismissStorageNotice() = _uiState.update { it.copy(storageNotice = null) }
    fun clearModelLoadError() = _uiState.update { it.copy(modelLoadError = null) }

    fun createNewSession() {
        val session = ChatSession(title = "محادثة جديدة")
        _uiState.update { it.copy(sessions = listOf(session) + it.sessions, activeSessionId = session.id, showSettings = false) }
        persistSessions(); refreshContextUsage()
    }

    fun selectSession(sessionId: String) {
        _uiState.update { it.copy(activeSessionId = sessionId, showSettings = false) }
        refreshContextUsage()
    }

    fun deleteSession(sessionId: String) {
        _uiState.update { state ->
            val rem = state.sessions.filterNot { it.id == sessionId }.ifEmpty { listOf(ChatSession(title = "محادثة جديدة")) }
            state.copy(sessions = rem, activeSessionId = if (state.activeSessionId == sessionId) rem.first().id else state.activeSessionId)
        }
        persistSessions(); refreshContextUsage()
    }

    fun updateSettings(newSettings: AppSettings) {
        val normalized = normalizeSettings(newSettings)
        val m = normalized.modelSettings
        val key = modelKey(m.resolvedLocalPath, m.modelFormat, m.contextLength, m.threads)
        val needsReload = m.resolvedLocalPath.isNotBlank() &&
            !m.resolvedLocalPath.startsWith("content://", ignoreCase = true) &&
            key != lastLoadedModelKey
        if (needsReload) _uiState.update { it.copy(isModelLoading = true, isModelReady = false) }
        viewModelScope.launch {
            app.settingsRepository.updateSettings(normalized)
            // The settings flow normally triggers autoload; this covers the case where the
            // emitted value is identical to the previous one (rare DataStore edge cases).
            if (needsReload && !_uiState.value.isModelReady) {
                loadCurrentModel(normalized, showSuccessNotice = false)
            }
        }
    }

    fun reloadModel() {
        viewModelScope.launch { loadCurrentModel(_uiState.value.settings, showSuccessNotice = true) }
    }

    fun onModelFileSelected(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isModelLoading = true, modelLoadError = null, storageNotice = null) }
            val mode = _uiState.value.settings.modelSettings.storageMode
            runCatching {
                tryPersistUriPermission(uri)
                val res = withContext(Dispatchers.IO) { app.storageManager.resolveModelStorage(uri, mode) }
                val nextModel = _uiState.value.settings.modelSettings.copy(
                    modelUri = uri.toString(),
                    modelDisplayName = res.displayName,
                    resolvedLocalPath = res.resolvedPath,
                    modelFormat = res.format
                )
                val nextSettings = normalizeSettings(_uiState.value.settings.copy(modelSettings = nextModel))
                app.settingsRepository.updateSettings(nextSettings)
                val loadResult = withContext(Dispatchers.Default) { app.inferenceRouter.load(nextSettings.modelSettings) }
                loadResult.getOrThrow()
                lastLoadedModelKey = modelKey(nextModel.resolvedLocalPath, nextModel.modelFormat, nextModel.contextLength, nextModel.threads)
                _uiState.update {
                    it.copy(
                        isModelLoading = false,
                        isModelReady = true,
                        modelLoadError = null,
                        storageNotice = res.reasonAr
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isModelLoading = false,
                        isModelReady = false,
                        modelLoadError = err.message ?: "فشل تحميل النموذج.",
                        storageNotice = "خطأ في استيراد/تحميل النموذج: ${err.message ?: "خطأ غير معروف"}"
                    )
                }
            }
        }
    }

    fun toggleRagCollection(collectionId: String, enabled: Boolean) {
        app.ragEngine.toggleCollection(collectionId, enabled)
        _uiState.update { it.copy(ragCollections = app.ragEngine.getCollections()) }
    }

    fun addRagDocument(collectionId: String, title: String, content: String) {
        if (title.isBlank() || content.isBlank()) return
        app.ragEngine.addDocument(collectionId, title, content)
        _uiState.update { it.copy(ragCollections = app.ragEngine.getCollections()) }
    }

    fun sendMessage() {
        val state = _uiState.value
        val promptText = state.inputText.trim()
        if (promptText.isEmpty() || state.isGenerating) return
        val session = state.activeSession ?: return

        val model = state.settings.modelSettings
        if (model.resolvedLocalPath.isBlank() || model.modelFormat == ModelFormat.UNKNOWN) {
            _uiState.update { it.copy(modelLoadError = "لم يتم اختيار نموذج صالح بعد. اذهب إلى الإعدادات واختر نموذج GGUF أو ملف Edge Gallery مدعوم.") }
            return
        }

        val userMsg = ChatMessage(role = MessageRole.USER, content = promptText, attachmentUri = state.attachedImageUri)
        val assistantMsg = ChatMessage(role = MessageRole.ASSISTANT, content = "")
        val updatedSession = session.copy(
            title = if (session.messages.isEmpty()) promptText.take(36) else session.title,
            messages = session.messages + userMsg + assistantMsg,
            updatedAtMs = System.currentTimeMillis()
        )
        updateActiveSession(updatedSession)
        _uiState.update { it.copy(inputText = "", attachedImageUri = null, isGenerating = true, modelLoadError = null) }

        generationJob = viewModelScope.launch {
            val toolRecords = mutableListOf<ToolInvocationRecord>()
            var transientRag = ""
            var webSearchNote = ""
            try {
                // Ensure model is loaded before generation.
                ensureModelReadyForGeneration()
            } catch (e: CancellationException) {
                patchLastAssistant(assistantMsg.id, "تم إيقاف التوليد قبل بدئه.", null, toolRecords, false)
                persistSessions()
                _uiState.update { it.copy(isGenerating = false) }
                throw e
            } catch (e: Exception) {
                patchLastAssistant(assistantMsg.id, "تعذر بدء التوليد: ${e.message ?: "خطأ غير معروف"}", null, toolRecords, false)
                _uiState.update { it.copy(isGenerating = false, isModelReady = false, modelLoadError = e.message) }
                persistSessions()
                return@launch
            }

            if ("rag_search" in state.settings.modelSettings.enabledTools) {
                val r = app.toolRegistry.invoke("rag_search", mapOf("query" to promptText))
                toolRecords.add(r)
                transientRag = r.rawResult
            }
            if (state.webSearchEnabled) {
                val web = app.toolRegistry.invoke("web_search", mapOf("query" to promptText))
                toolRecords.add(web)
                webSearchNote = web.rawResult
            }

            val sessionForPrompt = (_uiState.value.activeSession ?: updatedSession).copy(
                messages = (_uiState.value.activeSession?.messages ?: updatedSession.messages).dropLast(1)
            )
            val transientContext = listOf(transientRag, webSearchNote).filter { it.isNotBlank() }.joinToString("\n\n")
            val live = _uiState.value
            val effectiveSettings = live.settings
            val effectiveModel = effectiveSettings.modelSettings
            val fullPrompt = compactionManager.buildPromptWithCompactedContext(
                session = sessionForPrompt,
                transientRagSnippet = transientContext,
                deepThinking = live.deepThinkingEnabled
            )
            val engine = app.inferenceRouter.selectEngine(effectiveModel.modelFormat)
            val buf = StringBuilder()
            var scheduleCompactAfter = false
            var haltedAtCritical = false

            try {
                engine.generateStream(GenerationRequest(fullPrompt, live.deepThinkingEnabled, userMsg.attachmentUri, effectiveModel)).collect { chunk ->
                    if (chunk.isEmpty()) return@collect
                    buf.append(chunk)
                    val raw = buf.toString()
                    patchLastAssistant(assistantMsg.id, stripThinking(raw), extractThinking(raw), toolRecords, false)

                    val used = TokenEstimator.estimateSessionTokens(_uiState.value.activeSession ?: updatedSession, transientContext)
                    when (compactionManager.evaluateDuringGeneration(used, effectiveModel.contextLength, effectiveModel.softCompactionThreshold, effectiveModel.criticalCompactionThreshold)) {
                        CompactionDecision.NONE -> Unit
                        CompactionDecision.SCHEDULE_AFTER_RESPONSE -> scheduleCompactAfter = true
                        CompactionDecision.HALT_AND_COMPACT_NOW -> {
                            haltedAtCritical = true
                            engine.stopGeneration()
                        }
                    }
                    refreshContextUsage(transientContext)
                }
            } catch (e: CancellationException) {
                val partial = stripThinking(buf.toString()).ifBlank { "تم إيقاف التوليد." }
                patchLastAssistant(assistantMsg.id, partial + "\n\n[تم إيقاف التوليد بواسطة المستخدم]", extractThinking(buf.toString()), toolRecords, false)
                persistSessions()
                refreshContextUsage(transientContext)
                _uiState.update { it.copy(isGenerating = false) }
                throw e
            } catch (e: Exception) {
                val current = stripThinking(buf.toString())
                val msg = if (current.isBlank()) "حدث خطأ أثناء التوليد: ${e.message ?: "خطأ غير معروف"}" else "$current\n\n[خطأ أثناء التوليد: ${e.message ?: "خطأ غير معروف"}]"
                patchLastAssistant(assistantMsg.id, msg, extractThinking(buf.toString()), toolRecords, false)
            }

            val finalRaw = buf.toString()
            val finalVisible = stripThinking(finalRaw)
            val finalThinking = extractThinking(finalRaw)
            if (haltedAtCritical) {
                patchLastAssistant(
                    assistantMsg.id,
                    (finalVisible.ifBlank { "تم إيقاف الرد." }) + "\n\n[تم إيقاف الرد عند العتبة الحرجة 98% للحفاظ على استقرار السياق]",
                    finalThinking,
                    toolRecords,
                    true
                )
                runCompactionNow("تم بلوغ 98% من سعة السياق: أُوقف الرد إجبارياً وتم تنفيذ ضغط تراكمي كامل.")
            } else {
                if (finalVisible.isBlank() && toolRecords.any { !it.isSuccess }) {
                    patchLastAssistant(assistantMsg.id, "لم يتم توليد رد. تحقق من تحميل النموذج أو إعداداته.", finalThinking, toolRecords, false)
                }
                if (scheduleCompactAfter) {
                    runCompactionNow("تم تجاوز 70% من سعة السياق: اكتمل الرد بالكامل ثم تم تنفيذ الضغط التراكمي بنجاح.")
                }
            }

            _uiState.update { it.copy(isGenerating = false) }
            persistSessions()
            refreshContextUsage(transientContext)
        }
    }

    fun stopGeneration() {
        app.inferenceRouter.stopAll()
        val job = generationJob
        generationJob = null
        if (job == null) {
            _uiState.update { it.copy(isGenerating = false) }
            persistSessions()
        } else {
            // The generation coroutine performs the final UI update and persistence in its
            // CancellationException handler. Keeping isGenerating=true prevents a new send
            // from racing with that cleanup.
            job.cancel()
        }
    }

    private suspend fun ensureModelReadyForGeneration() {
        val s = _uiState.value.settings
        val m = s.modelSettings
        val key = modelKey(m.resolvedLocalPath, m.modelFormat, m.contextLength, m.threads)
        if (_uiState.value.isModelReady && lastLoadedModelKey == key) {
            // quick path existence check for local files
            if (m.resolvedLocalPath.startsWith("content://", ignoreCase = true) || File(m.resolvedLocalPath).exists()) return
        }
        loadCurrentModel(s, showSuccessNotice = false).getOrThrow()
    }

    private suspend fun loadCurrentModel(settings: AppSettings, showSuccessNotice: Boolean): Result<Unit> {
        val m = settings.modelSettings
        if (m.resolvedLocalPath.isBlank() && m.modelUri.isBlank()) {
            return Result.failure(IllegalStateException("لم يتم اختيار نموذج بعد."))
        }
        _uiState.update { it.copy(isModelLoading = true, modelLoadError = null) }
        return withContext(Dispatchers.Default) {
            runCatching {
                var resolvedPath = m.resolvedLocalPath
                var format = m.modelFormat
                var display = m.modelDisplayName
                var notice: String? = null

                // If we only have a content:// URI (or old unresolved path), try to resolve/copy it.
                if (resolvedPath.isBlank() || resolvedPath.startsWith("content://", ignoreCase = true)) {
                    val uriStr = m.modelUri
                    require(uriStr.isNotBlank()) { "مسار النموذج غير صالح. يرجى إعادة اختيار الملف." }
                    val uri = Uri.parse(uriStr)
                    val res = app.storageManager.resolveModelStorage(uri, m.storageMode)
                    resolvedPath = res.resolvedPath
                    format = res.format
                    display = res.displayName
                    notice = res.reasonAr
                    val updated = settings.copy(modelSettings = m.copy(
                        modelDisplayName = display,
                        resolvedLocalPath = resolvedPath,
                        modelFormat = format
                    ))
                    app.settingsRepository.updateSettings(normalizeSettings(updated))
                } else {
                    val f = File(resolvedPath)
                    if (!f.exists()) {
                        // fallback to original URI if present
                        if (m.modelUri.isNotBlank()) {
                            val uri = Uri.parse(m.modelUri)
                            val res = app.storageManager.resolveModelStorage(uri, m.storageMode)
                            resolvedPath = res.resolvedPath
                            format = res.format
                            display = res.displayName
                            notice = res.reasonAr
                            val updated = settings.copy(modelSettings = m.copy(
                                modelDisplayName = display,
                                resolvedLocalPath = resolvedPath,
                                modelFormat = format
                            ))
                            app.settingsRepository.updateSettings(normalizeSettings(updated))
                        } else {
                            error("ملف النموذج غير موجود على الجهاز: $resolvedPath")
                        }
                    }
                }

                val effectiveSettings = _uiState.value.settings.modelSettings.copy(
                    modelDisplayName = display,
                    resolvedLocalPath = resolvedPath,
                    modelFormat = format
                )
                app.inferenceRouter.load(effectiveSettings).getOrThrow()
                lastLoadedModelKey = modelKey(resolvedPath, format, effectiveSettings.contextLength, effectiveSettings.threads)
                _uiState.update {
                    it.copy(
                        isModelLoading = false,
                        isModelReady = true,
                        modelLoadError = null,
                        storageNotice = when {
                            notice != null -> notice
                            showSuccessNotice -> "تم تحميل النموذج بنجاح."
                            else -> it.storageNotice
                        }
                    )
                }
            }.onFailure { e ->
                _uiState.update {
                    it.copy(
                        isModelLoading = false,
                        isModelReady = false,
                        modelLoadError = e.message ?: "فشل تحميل النموذج."
                    )
                }
            }
        }
    }

    private fun maybeAutoloadModel(old: AppSettings, new: AppSettings) {
        val m = new.modelSettings
        val hasModel = m.resolvedLocalPath.isNotBlank() || m.modelUri.isNotBlank()
        if (!hasModel) return
        val key = modelKey(m.resolvedLocalPath, m.modelFormat, m.contextLength, m.threads)
        val oldKey = modelKey(old.modelSettings.resolvedLocalPath, old.modelSettings.modelFormat, old.modelSettings.contextLength, old.modelSettings.threads)
        val shouldLoad = lastLoadedModelKey == null || (oldKey != key && lastLoadedModelKey != key)
        if (shouldLoad && !_uiState.value.isModelLoading && !_uiState.value.isGenerating) {
            viewModelScope.launch { loadCurrentModel(new, showSuccessNotice = false) }
        }
    }

    private fun tryPersistUriPermission(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        runCatching {
            app.contentResolver.takePersistableUriPermission(uri, flags)
        }
    }

    private fun normalizeSettings(settings: AppSettings): AppSettings {
        val m = settings.modelSettings
        val soft = m.softCompactionThreshold.coerceIn(0.50f, 0.90f)
        val critical = m.criticalCompactionThreshold.coerceIn(0.90f, 0.99f).coerceAtLeast(soft + 0.05f).coerceAtMost(0.99f)
        val safeSoft = soft.coerceAtMost(critical - 0.05f)
        return settings.copy(
            modelSettings = m.copy(
                contextLength = m.contextLength.coerceIn(1024, 32768),
                threads = m.threads.coerceIn(1, 12),
                temperature = m.temperature.coerceIn(0f, 2f),
                topP = m.topP.coerceIn(0.05f, 1f),
                repeatPenalty = m.repeatPenalty.coerceIn(1f, 2f),
                softCompactionThreshold = safeSoft,
                criticalCompactionThreshold = critical
            )
        )
    }

    private fun modelKey(path: String, format: ModelFormat, ctx: Int, threads: Int): String = "$format|$ctx|$threads|$path"

    private fun runCompactionNow(reasonAr: String) {
        val current = _uiState.value.activeSession ?: return
        val result = compactionManager.compactSession(current, _uiState.value.settings.modelSettings.contextLength, 2, reasonAr)
        updateActiveSession(result.updatedSession)
        if (_uiState.value.settings.showCompactionNotifications) {
            _uiState.update { it.copy(compactionNotice = "$reasonAr (${result.previousTokens} → ${result.newTokens} رمز)") }
        }
    }

    private fun refreshContextUsage(transientRag: String = "") {
        val session = _uiState.value.activeSession ?: return
        val m = _uiState.value.settings.modelSettings
        _uiState.update { it.copy(contextUsage = compactionManager.snapshot(session, m.contextLength, m.softCompactionThreshold, m.criticalCompactionThreshold, transientRag)) }
    }

    private fun updateActiveSession(updated: ChatSession) =
        _uiState.update { s -> s.copy(sessions = s.sessions.map { if (it.id == updated.id) updated else it }) }

    private fun patchLastAssistant(id: String, content: String, thinking: String?, tools: List<ToolInvocationRecord>, halted: Boolean) {
        _uiState.update { s ->
            s.copy(sessions = s.sessions.map { sess ->
                if (sess.id != s.activeSessionId) sess
                else sess.copy(messages = sess.messages.map { m ->
                    if (m.id != id) m else m.copy(content = content, thinkingTrace = thinking, toolCalls = tools, wasHaltedAtCriticalThreshold = halted)
                })
            })
        }
    }

    private fun persistSessions() {
        viewModelScope.launch { app.chatRepository.saveSessions(_uiState.value.sessions) }
    }

    private fun extractThinking(raw: String): String? {
        val a = raw.indexOf("<think>")
        if (a < 0) return null
        val b = raw.indexOf("</think>", startIndex = a + 7)
        return if (b > a) raw.substring(a + 7, b).trim().ifBlank { null } else raw.substring(a + 7).trim().ifBlank { null }
    }

    private fun stripThinking(raw: String): String {
        if (!raw.contains("<think>")) return raw.trimStart()
        val closed = raw.replace(Regex("<think>[\\s\\S]*?</think>"), "")
        return closed.replace(Regex("<think>[\\s\\S]*$"), "").trimStart()
    }
}

class ChatViewModelFactory(private val app: LgptApplication) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
}
