package com.ai.lgpt.me

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ai.lgpt.me.data.model.AppThemeMode
import com.ai.lgpt.me.ui.navigation.LgptRootScreen
import com.ai.lgpt.me.ui.theme.LgptTheme
import com.ai.lgpt.me.ui.viewmodel.ChatViewModel
import com.ai.lgpt.me.ui.viewmodel.ChatViewModelFactory

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as LgptApplication

        setContent {
            val viewModel: ChatViewModel = viewModel(factory = ChatViewModelFactory(app))
            val uiState by viewModel.uiState.collectAsState()
            val darkTheme = when (uiState.settings.themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                LgptTheme(darkTheme = darkTheme) {
                    LgptRootScreen(viewModel = viewModel)
                }
            }
        }
    }
}
