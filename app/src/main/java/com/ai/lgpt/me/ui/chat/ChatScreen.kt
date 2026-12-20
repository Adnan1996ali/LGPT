package com.ai.lgpt.me.ui.chat

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.ai.lgpt.me.data.model.ChatMessage
import com.ai.lgpt.me.data.model.MessageRole
import com.ai.lgpt.me.ui.viewmodel.ChatUiState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    uiState: ChatUiState,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onToggleDeepThinking: () -> Unit,
    onToggleWebSearch: () -> Unit,
    onAttachImage: (Uri?) -> Unit,
    onDismissCompactionNotice: () -> Unit
) {
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { onAttachImage(it) }
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) onInputChange(listOf(uiState.inputText, spoken).filter { it.isNotBlank() }.joinToString(" "))
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(uiState.activeSession?.title ?: "LGPT", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        val status = when {
                            uiState.isModelLoading -> "جاري تحميل النموذج..."
                            uiState.modelLoadError != null -> "خطأ في تحميل النموذج"
                            uiState.isModelReady -> "النموذج جاهز"
                            else -> uiState.settings.modelSettings.modelDisplayName
                        }
                        Text(status, style = MaterialTheme.typography.labelSmall, color = if (uiState.modelLoadError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onOpenDrawer) { Icon(Icons.Default.Menu, contentDescription = "القائمة") } },
                actions = { IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, contentDescription = "الإعدادات") } }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (uiState.settings.showContextMeter) {
                val u = uiState.contextUsage
                val c = when {
                    u.isCriticalThresholdReached -> MaterialTheme.colorScheme.error
                    u.isSoftThresholdReached -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary
                }
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("السياق: ${u.usedTokens} / ${u.maxTokens}", style = MaterialTheme.typography.labelSmall, color = c)
                        Text("${u.percent}%", style = MaterialTheme.typography.labelSmall, color = c)
                    }
                    LinearProgressIndicator(progress = { u.ratio }, modifier = Modifier.fillMaxWidth().height(4.dp), color = c)
                }
            }

            if (uiState.modelLoadError != null) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(uiState.modelLoadError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(10.dp))
                }
            }
            AnimatedVisibility(visible = uiState.compactionNotice != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(uiState.compactionNotice.orEmpty(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = onDismissCompactionNotice) { Icon(Icons.Default.Close, contentDescription = "إغلاق") }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(uiState.activeSession?.messages.orEmpty(), key = { it.id }) { msg ->
                    ChatMessageBubble(msg)
                }
            }

            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.deepThinkingEnabled,
                            onClick = onToggleDeepThinking,
                            label = { Text("تفكير عميق") },
                            leadingIcon = { Icon(Icons.Default.Psychology, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                        FilterChip(
                            selected = uiState.webSearchEnabled,
                            onClick = onToggleWebSearch,
                            label = { Text("بحث ويب") },
                            leadingIcon = { Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    if (uiState.attachedImageUri != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                            AsyncImage(model = uiState.attachedImageUri, contentDescription = "صورة", modifier = Modifier.size(48.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("صورة مرفقة", style = MaterialTheme.typography.bodySmall)
                            IconButton(onClick = { onAttachImage(null) }) { Icon(Icons.Default.Close, contentDescription = "إزالة") }
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { imagePicker.launch("image/*") }) { Icon(Icons.Default.Image, contentDescription = "صورة") }
                        IconButton(onClick = {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("ar"))
                            }
                            runCatching { voiceLauncher.launch(intent) }
                        }) { Icon(Icons.Default.Mic, contentDescription = "صوت") }
                        OutlinedTextField(
                            value = uiState.inputText,
                            onValueChange = onInputChange,
                            placeholder = { Text("اكتب رسالتك هنا…") },
                            modifier = Modifier.weight(1f),
                            maxLines = 4,
                            shape = RoundedCornerShape(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        if (uiState.isGenerating) {
                            IconButton(onClick = onStop) { Icon(Icons.Default.Stop, contentDescription = "إيقاف", tint = MaterialTheme.colorScheme.error) }
                        } else {
                            IconButton(onClick = onSend) { Icon(Icons.Default.Send, contentDescription = "إرسال", tint = MaterialTheme.colorScheme.primary) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(message: ChatMessage) {
    val isUser = message.role == MessageRole.USER
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
        Surface(
            color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(if (isUser) 0.85f else 0.96f)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (!message.thinkingTrace.isNullOrBlank()) {
                    CollapsibleCard("مسار التفكير العميق", message.thinkingTrace)
                    Spacer(Modifier.height(6.dp))
                }
                message.toolCalls.forEach { call ->
                    CollapsibleCard("أداة: ${call.toolName} (${call.durationMs}ms)", "${call.resultSummary}\n${call.rawResult}")
                    Spacer(Modifier.height(6.dp))
                }
                Text(message.content, color = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun CollapsibleCard(title: String, body: String) {
    var expanded by remember { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
            }
            AnimatedVisibility(visible = expanded) {
                Text(body, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
