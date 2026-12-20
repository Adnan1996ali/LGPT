package com.ai.lgpt.me.ui.navigation

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import com.ai.lgpt.me.ui.chat.ChatDrawerContent
import com.ai.lgpt.me.ui.chat.ChatScreen
import com.ai.lgpt.me.ui.settings.SettingsScreen
import com.ai.lgpt.me.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.launch

@Composable
fun LgptRootScreen(viewModel: ChatViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    if (uiState.showSettings) {
        SettingsScreen(
            uiState = uiState,
            onBack = { viewModel.openSettings(false) },
            onUpdateSettings = viewModel::updateSettings,
            onPickModelUri = viewModel::onModelFileSelected,
            onReloadModel = viewModel::reloadModel,
            onToggleRagCollection = viewModel::toggleRagCollection,
            onAddRagDocument = viewModel::addRagDocument
        )
    } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ChatDrawerContent(
                    sessions = uiState.filteredSessions,
                    activeSessionId = uiState.activeSessionId,
                    searchQuery = uiState.searchQuery,
                    onSearchChange = viewModel::onSearchQueryChange,
                    onNewChat = { viewModel.createNewSession(); scope.launch { drawerState.close() } },
                    onSelectSession = { id -> viewModel.selectSession(id); scope.launch { drawerState.close() } },
                    onDeleteSession = viewModel::deleteSession,
                    onOpenSettings = { scope.launch { drawerState.close() }; viewModel.openSettings(true) }
                )
            }
        ) {
            ChatScreen(
                uiState = uiState,
                onOpenDrawer = { scope.launch { drawerState.open() } },
                onOpenSettings = { viewModel.openSettings(true) },
                onInputChange = viewModel::onInputChange,
                onSend = viewModel::sendMessage,
                onStop = viewModel::stopGeneration,
                onToggleDeepThinking = viewModel::toggleDeepThinking,
                onToggleWebSearch = viewModel::toggleWebSearch,
                onAttachImage = viewModel::attachImage,
                onDismissCompactionNotice = viewModel::dismissCompactionNotice
            )
        }
    }
}
