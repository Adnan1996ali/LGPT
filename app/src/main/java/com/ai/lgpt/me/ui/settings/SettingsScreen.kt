package com.ai.lgpt.me.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ai.lgpt.me.data.model.AppSettings
import com.ai.lgpt.me.data.model.AppThemeMode
import com.ai.lgpt.me.data.model.StorageMode
import com.ai.lgpt.me.ui.viewmodel.ChatUiState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    uiState: ChatUiState,
    onBack: () -> Unit,
    onUpdateSettings: (AppSettings) -> Unit,
    onPickModelUri: (Uri) -> Unit,
    onReloadModel: () -> Unit,
    onToggleRagCollection: (String, Boolean) -> Unit,
    onAddRagDocument: (String, String, String) -> Unit
) {
    val settings = uiState.settings
    val model = settings.modelSettings
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPickModelUri(uri)
    }
    var newDocTitle by remember { mutableStateOf("") }
    var newDocContent by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("الإعدادات", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowForward, contentDescription = "رجوع") } }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text("1. إعدادات النموذج", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("الملف: ${model.modelDisplayName}", fontWeight = FontWeight.SemiBold)
                        Text("التنسيق: ${model.modelFormat.labelAr}", style = MaterialTheme.typography.bodySmall)
                        Text("المسار المحلي: ${if (model.resolvedLocalPath.isBlank()) "(لم يتم التحميل بعد)" else model.resolvedLocalPath}", style = MaterialTheme.typography.bodySmall)
                        if (uiState.isModelLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("جارٍ نسخ/تحميل النموذج...", style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { modelPicker.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f), enabled = !uiState.isModelLoading) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("اختيار نموذج محلي (.gguf / .task / .bin)")
                            }
                            OutlinedButton(onClick = onReloadModel, enabled = !uiState.isModelLoading) {
                                Text("إعادة التحميل")
                            }
                        }
                        if (!uiState.storageNotice.isNullOrBlank()) {
                            Text(uiState.storageNotice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        if (!uiState.modelLoadError.isNullOrBlank()) {
                            Text(uiState.modelLoadError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Text("وضع التخزين", fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StorageMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = model.storageMode == mode,
                                    onClick = { onUpdateSettings(settings.copy(modelSettings = model.copy(storageMode = mode))) },
                                    label = { Text(mode.labelAr, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                        SliderRow("طول السياق (Context Length): ${model.contextLength}", model.contextLength.toFloat(), 1024f..16384f) {
                            onUpdateSettings(settings.copy(modelSettings = model.copy(contextLength = it.toInt())))
                        }
                        SliderRow("عدد الخيوط (Threads): ${model.threads}", model.threads.toFloat(), 1f..12f) {
                            onUpdateSettings(settings.copy(modelSettings = model.copy(threads = it.toInt())))
                        }
                        SliderRow("Temperature: ${String.format(Locale.US, "%.2f", model.temperature)}", model.temperature, 0f..1.5f) {
                            onUpdateSettings(settings.copy(modelSettings = model.copy(temperature = it)))
                        }
                        SliderRow("Top-P: ${String.format(Locale.US, "%.2f", model.topP)}", model.topP, 0.1f..1f) {
                            onUpdateSettings(settings.copy(modelSettings = model.copy(topP = it)))
                        }
                        SliderRow("Repeat Penalty: ${String.format(Locale.US, "%.2f", model.repeatPenalty)}", model.repeatPenalty, 1f..1.5f) {
                            onUpdateSettings(settings.copy(modelSettings = model.copy(repeatPenalty = it)))
                        }
                        SliderRow("عتبة الضغط الناعمة: ${(model.softCompactionThreshold * 100).toInt()}%", model.softCompactionThreshold, 0.50f..0.90f) {
                            onUpdateSettings(settings.copy(modelSettings = model.copy(softCompactionThreshold = it)))
                        }
                        SliderRow("العتبة الحرجة: ${(model.criticalCompactionThreshold * 100).toInt()}%", model.criticalCompactionThreshold, 0.90f..0.99f) {
                            onUpdateSettings(settings.copy(modelSettings = model.copy(criticalCompactionThreshold = it)))
                        }
                        listOf("rag_search" to "استرجاع RAG", "local_clock" to "الوقت والتاريخ", "local_calculator" to "الحاسبة").forEach { (id, title) ->
                            ToggleRow(title, id in model.enabledTools) { checked ->
                                val next = model.enabledTools.toMutableSet().apply { if (checked) add(id) else remove(id) }
                                onUpdateSettings(settings.copy(modelSettings = model.copy(enabledTools = next)))
                            }
                        }
                    }
                }
            }
            item {
                Text("2. إعدادات التطبيق والواجهة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AppThemeMode.entries.forEach { t ->
                                FilterChip(
                                    selected = settings.themeMode == t,
                                    onClick = { onUpdateSettings(settings.copy(themeMode = t)) },
                                    label = { Text(t.labelAr, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                        ToggleRow("إظهار عدّاد السياق", settings.showContextMeter) {
                            onUpdateSettings(settings.copy(showContextMeter = it))
                        }
                        ToggleRow("إشعارات ضغط السياق", settings.showCompactionNotifications) {
                            onUpdateSettings(settings.copy(showCompactionNotifications = it))
                        }
                    }
                }
            }
            item {
                Text("إدارة مجموعات RAG", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        uiState.ragCollections.forEach { col ->
                            ToggleRow("${col.name} (${col.documents.size})", col.enabled) { onToggleRagCollection(col.id, it) }
                        }
                        val firstId = uiState.ragCollections.firstOrNull()?.id
                        if (firstId != null) {
                            OutlinedTextField(value = newDocTitle, onValueChange = { newDocTitle = it }, label = { Text("عنوان الملاحظة") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(value = newDocContent, onValueChange = { newDocContent = it }, label = { Text("المحتوى") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
                            Button(onClick = { onAddRagDocument(firstId, newDocTitle, newDocContent); newDocTitle = ""; newDocContent = "" }, modifier = Modifier.fillMaxWidth()) {
                                Text("إضافة إلى قاعدة RAG المحلية")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
