package com.ai.lgpt.me.ui.viewmodel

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
import com.ai.lgpt.me.data.model.RagCollection
import com.ai.lgpt.me.data.model.ToolInvocationRecord
import com.ai.lgpt.me.engine.GenerationRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatUiState(
    val sessions: List<ChatSession> = emptyList(),
    val activeSessionId: String = "",
    val searchQuery: String = "",
    val inputText: String = "",
    val deepThinkingEnabled: Boolean = false,
    val webSearchEnabled: Boolean = false,
    val attachedImageUri: String? = null,
    val isGenerating: Boolean = false,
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

    init {
        viewModelScope.launch {
            val loaded = app.chatRepository.loadSessions()
            _uiState.update { it.copy(sessions = loaded, activeSessionId = loaded.firstOrNull()?.id.orEmpty(), ragCollections = app.ragEngine.getCollections()) }
            refreshContextUsage()
        }
        viewModelScope.launch {
            app.settingsRepository.settingsFlow.collect { s ->
                _uiState.update { it.copy(settings = s) }
                refreshContextUsage()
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
        viewModelScope.launch { app.settingsRepository.updateSettings(newSettings) }
    }

    fun onModelFileSelected(uri: Uri) {
        viewModelScope.launch {
            val mode = _uiState.value.settings.modelSettings.storageMode
            runCatching {
                val res = app.storageManager.resolveModelStorage(uri, mode)
                val nextModel = _uiState.value.settings.modelSettings.copy(
                    modelUri = uri.toString(),
                    modelDisplayName = res.displayName,
                    resolvedLocalPath = res.resolvedPath,
                    modelFormat = res.format
                )
                app.settingsRepository.updateSettings(_uiState.value.settings.copy(modelSettings = nextModel))
                app.inferenceRouter.load(nextModel)
                _uiState.update { it.copy(storageNotice = res.reasonAr) }
            }.onFailure { err ->
                _uiState.update { it.copy(storageNotice = "خطأ في استيراد النموذج: ${err.message}") }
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

        val userMsg = ChatMessage(role = MessageRole.USER, content = promptText, attachmentUri = state.attachedImageUri)
        val assistantMsg = ChatMessage(role = MessageRole.ASSISTANT, content = "")
        val updatedSession = session.copy(
            title = if (session.messages.isEmpty()) promptText.take(36) else session.title,
            messages = session.messages + userMsg + assistantMsg,
            updatedAtMs = System.currentTimeMillis()
        )
        updateActiveSession(updatedSession)
        _uiState.update { it.copy(inputText = "", attachedImageUri = null, isGenerating = true) }

        generationJob = viewModelScope.launch {
            val toolRecords = mutableListOf<ToolInvocationRecord>()
            var transientRag = ""
            if ("rag_search" in state.settings.modelSettings.enabledTools) {
                val r = app.toolRegistry.invoke("rag_search", mapOf("query" to promptText))
                toolRecords.add(r)
                transientRag = r.rawResult
            }
            if (state.webSearchEnabled) {
                toolRecords.add(app.toolRegistry.invoke("web_search", mapOf("query" to promptText)))
            }

            val fullPrompt = compactionManager.buildPromptWithCompactedContext(
                session = updatedSession.copy(messages = updatedSession.messages.dropLast(1)),
                transientRagSnippet = transientRag,
                deepThinking = state.deepThinkingEnabled
            )
            val engine = app.inferenceRouter.selectEngine(state.settings.modelSettings.modelFormat)
            val buf = StringBuilder()
            var scheduleCompactAfter = false
            var haltedAtCritical = false

            engine.generateStream(GenerationRequest(fullPrompt, state.deepThinkingEnabled, userMsg.attachmentUri, state.settings.modelSettings)).collect { chunk ->
                buf.append(chunk)
                val raw = buf.toString()
                patchLastAssistant(assistantMsg.id, stripThinking(raw), extractThinking(raw), toolRecords, false)

                val used = TokenEstimator.estimateSessionTokens(_uiState.value.activeSession ?: updatedSession, transientRag)
                when (compactionManager.evaluateDuringGeneration(used, state.settings.modelSettings.contextLength, state.settings.modelSettings.softCompactionThreshold, state.settings.modelSettings.criticalCompactionThreshold)) {
                    CompactionDecision.NONE -> Unit
                    CompactionDecision.SCHEDULE_AFTER_RESPONSE -> scheduleCompactAfter = true
                    CompactionDecision.HALT_AND_COMPACT_NOW -> {
                        haltedAtCritical = true
                        engine.stopGeneration()
                    }
                }
                refreshContextUsage(transientRag)
            }

            if (haltedAtCritical) {
                patchLastAssistant(assistantMsg.id, stripThinking(buf.toString()) + "\n\n[تم إيقاف الرد عند العتبة الحرجة 98% للحفاظ على استقرار السياق]", extractThinking(buf.toString()), toolRecords, true)
                runCompactionNow("تم بلوغ 98% من سعة السياق: أُوقف الرد إجبارياً وتم تنفيذ ضغط تراكمي كامل.")
            } else if (scheduleCompactAfter) {
                runCompactionNow("تم تجاوز 70% من سعة السياق: اكتمل الرد بالكامل ثم تم تنفيذ الضغط التراكمي بنجاح.")
            }

            _uiState.update { it.copy(isGenerating = false) }
            persistSessions()
            refreshContextUsage()
        }
    }

    fun stopGeneration() {
        app.inferenceRouter.stopAll()
        generationJob?.cancel()
        _uiState.update { it.copy(isGenerating = false) }
        persistSessions()
    }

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
        val b = raw.indexOf("</think>")
        return if (a >= 0 && b > a) raw.substring(a + 7, b).trim() else null
    }

    private fun stripThinking(raw: String): String =
        raw.replace(Regex("<think>[\\s\\S]*?</think>"), "").trimStart()
}

class ChatViewModelFactory(private val app: LgptApplication) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = ChatViewModel(app) as T
}
