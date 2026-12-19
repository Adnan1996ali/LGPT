package com.ai.lgpt.me.data.repository

import android.content.Context
import com.ai.lgpt.me.data.model.ChatSession
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class ChatRepository(context: Context) {
    private val gson = Gson()
    private val storeFile = File(context.filesDir, "lgpt_sessions.json")

    suspend fun loadSessions(): List<ChatSession> = withContext(Dispatchers.IO) {
        if (!storeFile.exists()) return@withContext listOf(ChatSession(title = "محادثة جديدة"))
        runCatching {
            val type = object : TypeToken<List<ChatSession>>() {}.type
            val list: List<ChatSession>? = gson.fromJson(storeFile.readText(), type)
            if (list.isNullOrEmpty()) listOf(ChatSession(title = "محادثة جديدة")) else list
        }.getOrElse { listOf(ChatSession(title = "محادثة جديدة")) }
    }

    suspend fun saveSessions(sessions: List<ChatSession>) = withContext(Dispatchers.IO) {
        runCatching { storeFile.writeText(gson.toJson(sessions)) }
    }
}
