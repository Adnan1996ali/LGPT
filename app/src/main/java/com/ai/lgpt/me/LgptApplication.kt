package com.ai.lgpt.me

import android.app.Application
import com.ai.lgpt.me.data.repository.ChatRepository
import com.ai.lgpt.me.data.repository.SettingsRepository
import com.ai.lgpt.me.engine.LocalInferenceRouter
import com.ai.lgpt.me.rag.LocalRagEngine
import com.ai.lgpt.me.storage.ModelStorageManager
import com.ai.lgpt.me.tools.DefaultTools
import com.ai.lgpt.me.tools.ToolRegistry

class LgptApplication : Application() {
    lateinit var settingsRepository: SettingsRepository private set
    lateinit var chatRepository: ChatRepository private set
    lateinit var storageManager: ModelStorageManager private set
    lateinit var ragEngine: LocalRagEngine private set
    lateinit var toolRegistry: ToolRegistry private set
    lateinit var inferenceRouter: LocalInferenceRouter private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        chatRepository = ChatRepository(this)
        storageManager = ModelStorageManager(this)
        ragEngine = LocalRagEngine(this)
        toolRegistry = ToolRegistry().apply {
            registerAll(DefaultTools.createAll(ragEngine))
        }
        inferenceRouter = LocalInferenceRouter(this)
    }
}
