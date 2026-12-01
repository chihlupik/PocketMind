package com.example.androidaimanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    private val viewModel: AiViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AiChatScreen(viewModel)
                }
            }
        }
    }
}

@Composable
fun getLogColor(log: String): Color {
    return when {
        log.startsWith("[Err]") || log.contains("FATAL") || log.contains("Error", ignoreCase = true) -> Color.Red
        log.startsWith("[Perf]") -> Color.Cyan
        log.startsWith("[App]") || log.startsWith("[UI]") -> Color.White
        log.startsWith("[User]") -> Color(0xFF81C784)
        log.startsWith("[AI]") || log.startsWith("[AI Response]") -> Color(0xFF64B5F6)
        log.startsWith("[Shell]") || log.startsWith("[Direct Exec]") || log.startsWith("[Skill Exec]") -> Color(0xFFFFB74D)
        log.startsWith("[Security]") -> Color.Yellow
        log.startsWith("[Skills]") -> Color(0xFFCE93D8)
        else -> Color.Green
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AiChatScreen(viewModel: AiViewModel) {
    var userInput by rememberSaveable { mutableStateOf("") }
    var showLogs by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showModelsDialog by rememberSaveable { mutableStateOf(false) }
    var showSkillsDialog by rememberSaveable { mutableStateOf(false) }
    var showRunSkillDialog by rememberSaveable { mutableStateOf(false) }
    
    // For argument prompt
    var skillToRun by remember { mutableStateOf<UserSkill?>(null) }

    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }
    var showFullScreenLogs by remember { mutableStateOf(false) }
    var fullScreenText by remember { mutableStateOf<String?>(null) }
    var showOverflowMenu by remember { mutableStateOf(false) }

    val chatListState = rememberLazyListState()
    val logListState = rememberLazyListState()
    val chatMessages by viewModel.chatMessages.collectAsState()
    val logList by viewModel.logList.collectAsState()
    val isAiReady by viewModel.isAiReady.collectAsState()
    val isGenerating by viewModel.isGenerating.collectAsState()
    val allChats by viewModel.allChats.collectAsState()
    val pendingCommand by viewModel.pendingCommand.collectAsState()
    val isRootAvailable by viewModel.isRootAvailable.collectAsState()
    val isShizukuReady by viewModel.isShizukuReady.collectAsState()
    val availableModels by viewModel.availableModels.collectAsState()
    val currentMode by viewModel.currentMode.collectAsState()
    val skillsList by viewModel.skillsList.collectAsState()

    val isImeVisible = WindowInsets.isImeVisible

    // --- Small log auto-scroll ---
    var wasAtBottomSmall by remember { mutableStateOf(true) }
    LaunchedEffect(logListState, showLogs) {
        if (!showLogs) return@LaunchedEffect
        snapshotFlow {
            val info = logListState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount == 0 || lastVisible >= info.totalItemsCount - 1
        }.collect { atBottom -> wasAtBottomSmall = atBottom }
    }
    LaunchedEffect(logList.size, showLogs) {
        if (showLogs && wasAtBottomSmall && logList.isNotEmpty()) {
            logListState.scrollToItem(logList.size - 1)
        }
    }

    LaunchedEffect(chatMessages.size) {
        if (chatMessages.isNotEmpty()) chatListState.animateScrollToItem(chatMessages.size - 1)
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {

        // --- TOP BAR ---
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (isAiReady) "Ready" else "No Model", style = MaterialTheme.typography.labelMedium, color = if (isAiReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                Text("Root", style = MaterialTheme.typography.labelMedium, color = if (isRootAvailable) Color(0xFF4CAF50) else Color.Gray)
                Text("Shizuku", style = MaterialTheme.typography.labelMedium, color = if (isShizukuReady) Color(0xFF2196F3) else Color.Gray)
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                // Mode Toggle Chip
                TextButton(
                    onClick = { viewModel.setMode(if (currentMode == AiMode.CHAT) AiMode.EXECUTE else AiMode.CHAT) },
                    colors = ButtonDefaults.textButtonColors(contentColor = if (currentMode == AiMode.EXECUTE) Color(0xFFFFB74D) else MaterialTheme.colorScheme.primary)
                ) {
                    Text(if (currentMode == AiMode.EXECUTE) "EXEC MODE" else "CHAT MODE", fontSize = 12.sp, style = MaterialTheme.typography.labelMedium)
                }

                // Overflow Menu
                Box {
                    IconButton(onClick = { showOverflowMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Menu")
                    }
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("AI Models") },
                            onClick = { showModelsDialog = true; showOverflowMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text("Manage Skills") },
                            onClick = { showSkillsDialog = true; showOverflowMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text("Chat History") },
                            onClick = { showHistory = true; showOverflowMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (showLogs) "Hide Logs" else "Show Logs") },
                            onClick = { showLogs = !showLogs; showOverflowMenu = false }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete Chat", color = Color.Red) },
                            onClick = { showDeleteConfirm = true; showOverflowMenu = false }
                        )
                    }
                }
            }
        }

        // Предупреждение, если модель не загружена
        if (!isAiReady) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(8.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ИИ не выбран или не скачан. Нажмите кнопку меню -> AI Models, чтобы скачать модель.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { showModelsDialog = true }) {
                        Text("Модели")
                    }
                }
            }
        }

        // --- CHAT LIST ---
        LazyColumn(
            state = chatListState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(chatMessages, key = { it.id }) { msg ->
                MessageBubble(message = msg, onExpand = { fullScreenText = it })
            }
        }

        // --- INPUT FIELD ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = userInput, onValueChange = { userInput = it },
                placeholder = { 
                    Text(
                        when {
                            !isAiReady -> "Download a model first..."
                            currentMode == AiMode.EXECUTE -> "Describe command to run..."
                            else -> "Type a message..."
                        }
                    ) 
                },
                modifier = Modifier.weight(1f), enabled = isAiReady && !isGenerating
            )
            Spacer(Modifier.width(8.dp))

            // Play Button to Run Skills directly
            IconButton(
                onClick = { showRunSkillDialog = true },
                enabled = isAiReady && !isGenerating,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Run Skill", tint = MaterialTheme.colorScheme.primary)
            }

            Spacer(Modifier.width(4.dp))

            if (isGenerating) {
                Button(
                    onClick = { viewModel.stopGeneration() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red)
                ) {
                    Text("Stop")
                }
            } else {
                Button(
                    onClick = { viewModel.processCommand(userInput.trim()); userInput = "" },
                    enabled = isAiReady && userInput.isNotBlank()
                ) {
                    Text("Send")
                }
            }
        }

        // --- SMALL LOG WINDOW ---
        if (showLogs && !isImeVisible) {
            Surface(
                modifier = Modifier
                    .height(160.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .padding(bottom = 8.dp)
                    .navigationBarsPadding()
                    .clickable { showFullScreenLogs = true },
                color = Color.Black,
                shape = RoundedCornerShape(8.dp)
            ) {
                if (logList.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No logs yet", color = Color.Gray, fontSize = 12.sp)
                    }
                } else {
                    LazyColumn(state = logListState, modifier = Modifier.fillMaxSize().padding(8.dp)) {
                        items(logList) { log ->
                            Text(text = log, color = getLogColor(log), fontSize = 11.sp, fontFamily = FontFamily.Monospace, softWrap = true)
                        }
                    }
                }
            }
        } else if (!showLogs) {
            Spacer(Modifier.navigationBarsPadding())
        }
    }

    // --- RUN SKILL: SELECT DIALOG ---
    if (showRunSkillDialog) {
        Dialog(onDismissRequest = { showRunSkillDialog = false }) {
            Surface(modifier = Modifier.fillMaxWidth().wrapContentHeight(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Run a Skill", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(12.dp))
                    
                    if (skillsList.isEmpty()) {
                        Text("No skills saved yet. Add one in the 3-dot menu.", color = Color.Gray)
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                            items(skillsList) { skill ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        skillToRun = skill
                                        showRunSkillDialog = false
                                    }.padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text(skill.name, style = MaterialTheme.typography.bodyLarge)
                                        Text(skill.config.optString("command"), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                    }
                                }
                                Divider(color = Color.LightGray)
                            }
                        }
                    }
                }
            }
        }
    }

    // --- RUN SKILL: ARGUMENTS DIALOG ---
    if (skillToRun != null) {
        var args by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { skillToRun = null },
            title = { Text("Run: ${skillToRun!!.name}") },
            text = { 
                Column {
                    Text("Base command: `${skillToRun!!.config.optString("command")}`", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = args,
                        onValueChange = { args = it },
                        label = { Text("Arguments (optional)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.runSkillDirect(skillToRun!!.name, args)
                    skillToRun = null
                }) {
                    Text("Run", color = Color.Green)
                }
            },
            dismissButton = {
                TextButton(onClick = { skillToRun = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // --- MANAGE SKILLS DIALOG ---
    if (showSkillsDialog) {
        var newSkillName by remember { mutableStateOf("") }
        var newSkillCmd by remember { mutableStateOf("") }

        Dialog(onDismissRequest = { showSkillsDialog = false }) {
            Surface(modifier = Modifier.fillMaxWidth().wrapContentHeight(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Manage Skills", style = MaterialTheme.typography.titleLarge)
                        IconButton(onClick = { showSkillsDialog = false }) { Icon(Icons.Default.Close, contentDescription = "Close") }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    
                    OutlinedTextField(
                        value = newSkillName,
                        onValueChange = { newSkillName = it },
                        label = { Text("Skill Name") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newSkillCmd,
                        onValueChange = { newSkillCmd = it },
                        label = { Text("Shell Command") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { 
                            if (newSkillName.isNotBlank() && newSkillCmd.isNotBlank()) {
                                viewModel.addSkillDirect(newSkillName, newSkillCmd)
                                newSkillName = ""; newSkillCmd = ""
                            }
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("Add Skill")
                    }

                    Divider(modifier = Modifier.padding(vertical = 12.dp))
                    
                    if (skillsList.isEmpty()) {
                        Text("No skills saved yet.", style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
                    } else {
                        LazyColumn(modifier = Modifier.heightIn(max = 250.dp)) {
                            items(skillsList) { skill ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(skill.name, style = MaterialTheme.typography.titleSmall)
                                        Text(skill.config.optString("command"), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                    }
                                    IconButton(onClick = { viewModel.deleteSkillDirect(skill.name) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.Red)
                                    }
                                }
                                Divider(color = Color.LightGray)
                            }
                        }
                    }
                }
            }
        }
    }

    // --- MODELS DIALOG ---
    if (showModelsDialog) {
        Dialog(onDismissRequest = { showModelsDialog = false }) {
            Surface(modifier = Modifier.fillMaxWidth().wrapContentHeight(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Управление ИИ моделями", style = MaterialTheme.typography.titleLarge)
                        IconButton(onClick = { showModelsDialog = false }) { Icon(Icons.Default.Close, contentDescription = "Close") }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Выберите модель для скачивания или активации:", style = MaterialTheme.typography.bodyMedium, color = Color.Gray)
                    Spacer(modifier = Modifier.height(12.dp))

                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(300.dp)) {
                        items(availableModels) { model ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Text(text = model.name, style = MaterialTheme.typography.titleMedium)
                                    Text(text = model.sizeDesc, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                                    Spacer(modifier = Modifier.height(8.dp))

                                    if (model.isDownloading) {
                                        LinearProgressIndicator(progress = { model.downloadProgress }, modifier = Modifier.fillMaxWidth())
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(text = "Скачивание: ${(model.downloadProgress * 100).toInt()}%", fontSize = 12.sp)
                                    } else {
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                                            if (model.isDownloaded) {
                                                Button(
                                                    onClick = { viewModel.loadModel(model.fileName); showModelsDialog = false },
                                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                                    modifier = Modifier.padding(end = 8.dp)
                                                ) {
                                                    Text("Активировать")
                                                }
                                                OutlinedButton(
                                                    onClick = { viewModel.deleteModel(model.fileName) },
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.Red)
                                                ) {
                                                    Text("Удалить")
                                                }
                                            } else {
                                                Button(
                                                    onClick = { viewModel.downloadModel(model.id) }
                                                ) {
                                                    Text("Скачать")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // --- FULL SCREEN LOGS ---
    if (showFullScreenLogs) {
        val clipboardManager = LocalClipboardManager.current
        val vScroll = rememberScrollState()
        val hScroll = rememberScrollState()

        var wasAtBottomFull by remember { mutableStateOf(true) }

        LaunchedEffect(showFullScreenLogs) {
            if (!showFullScreenLogs) return@LaunchedEffect
            withFrameNanos { }
            if (vScroll.maxValue > 0) vScroll.scrollTo(vScroll.maxValue)
            wasAtBottomFull = true
        }

        LaunchedEffect(showFullScreenLogs) {
            if (!showFullScreenLogs) return@LaunchedEffect
            snapshotFlow { Triple(vScroll.value, vScroll.maxValue, vScroll.isScrollInProgress) }
                .collect { (value, max, scrolling) ->
                    if (!scrolling && max > 0) {
                        wasAtBottomFull = value >= max - 50
                    }
                }
        }

        LaunchedEffect(logList.size, showFullScreenLogs) {
            if (showFullScreenLogs && wasAtBottomFull) {
                withFrameNanos { }
                if (vScroll.maxValue > 0) vScroll.scrollTo(vScroll.maxValue)
            }
        }

        Dialog(onDismissRequest = { showFullScreenLogs = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp).statusBarsPadding()) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("System Logs", color = Color.Gray, style = MaterialTheme.typography.titleMedium)
                        Row {
                            TextButton(onClick = { clipboardManager.setText(AnnotatedString(logList.joinToString("\n"))) }) {
                                Text("Copy All", color = Color.Green)
                            }
                            TextButton(onClick = { viewModel.clearLogs() }) {
                                Text("Clear", color = Color.Yellow)
                            }
                            TextButton(onClick = { showFullScreenLogs = false }) {
                                Text("Close", color = Color.Red)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        Column(modifier = Modifier.fillMaxSize().verticalScroll(vScroll).horizontalScroll(hScroll)) {
                            logList.forEach { log ->
                                Text(
                                    text = log,
                                    color = getLogColor(log),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    softWrap = false,
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // --- FULL SCREEN MESSAGE ---
    if (fullScreenText != null) {
        val clipboardManager = LocalClipboardManager.current
        Dialog(onDismissRequest = { fullScreenText = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
                Column(modifier = Modifier.fillMaxSize().padding(16.dp).statusBarsPadding()) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Message Output", color = Color.Gray, style = MaterialTheme.typography.titleMedium)
                        Row {
                            TextButton(onClick = { clipboardManager.setText(AnnotatedString(fullScreenText ?: "")) }) {
                                Text("Copy", color = Color.Green)
                            }
                            TextButton(onClick = { fullScreenText = null }) {
                                Text("Close", color = Color.Red)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        Text(
                            text = fullScreenText ?: "", color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 13.sp, softWrap = false,
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())
                        )
                    }
                }
            }
        }
    }

    // --- APPROVAL DIALOG ---
    if (pendingCommand != null) {
        AlertDialog(
            onDismissRequest = { viewModel.cancelCommand() },
            title = { Text("Security Approval") },
            text = { Text("AI wants to execute the following command:\n\n${pendingCommand}") },
            confirmButton = { TextButton(onClick = { viewModel.confirmCommand() }) { Text("Allow", color = Color.Green) } },
            dismissButton = { TextButton(onClick = { viewModel.cancelCommand() }) { Text("Deny", color = Color.Red) } }
        )
    }

    // --- DELETE CHAT DIALOG ---
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Chat") },
            text = { Text("Are you sure you want to permanently delete this chat history?") },
            confirmButton = { TextButton(onClick = { viewModel.deleteCurrentChat(); showDeleteConfirm = false }) { Text("Delete", color = Color.Red) } },
            dismissButton = { TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") } }
        )
    }

    // --- HISTORY DIALOG ---
    if (showHistory) {
        var isSelectionMode by remember { mutableStateOf(false) }
        var selectedChatIds by remember { mutableStateOf(setOf<String>()) }

        LaunchedEffect(showHistory) {
            if (!showHistory) { isSelectionMode = false; selectedChatIds = emptySet() }
        }

        Dialog(onDismissRequest = { showHistory = false }) {
            Surface(modifier = Modifier.fillMaxSize(0.95f), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (isSelectionMode) "Select to Delete" else "Chat History", style = MaterialTheme.typography.titleLarge)
                        Row {
                            if (isSelectionMode) {
                                IconButton(onClick = { isSelectionMode = false; selectedChatIds = emptySet() }) { Icon(Icons.Default.Close, contentDescription = "Cancel") }
                            } else {
                                IconButton(onClick = { viewModel.startNewChat(); showHistory = false }) { Icon(Icons.Default.Add, contentDescription = "New Chat", tint = MaterialTheme.colorScheme.primary) }
                                IconButton(onClick = { isSelectionMode = true }) { Icon(Icons.Default.Delete, contentDescription = "Select", tint = Color.Red) }
                                IconButton(onClick = { showHistory = false }) { Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.Gray) }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(allChats) { chat ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    if (isSelectionMode) {
                                        selectedChatIds = if (chat.id in selectedChatIds) selectedChatIds - chat.id else selectedChatIds + chat.id
                                    } else {
                                        viewModel.loadChat(chat.id); showHistory = false
                                    }
                                }.padding(vertical = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isSelectionMode) {
                                    Checkbox(
                                        checked = chat.id in selectedChatIds,
                                        onCheckedChange = { checked ->
                                            selectedChatIds = if (checked) selectedChatIds + chat.id else selectedChatIds - chat.id
                                        }
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(text = chat.title, style = MaterialTheme.typography.bodyLarge)
                            }
                            Divider(color = Color.LightGray)
                        }
                    }

                    if (isSelectionMode) {
                        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Button(onClick = { viewModel.deleteAllChats(); showHistory = false }, colors = ButtonDefaults.buttonColors(containerColor = Color.Red)) { Text("Delete All") }
                            Button(onClick = { viewModel.deleteSelectedChats(selectedChatIds.toList()); isSelectionMode = false; selectedChatIds = emptySet() }, enabled = selectedChatIds.isNotEmpty()) { Text("Delete (${selectedChatIds.size})") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MessageBubble(message: ChatMessage, onExpand: (String) -> Unit) {
    val isUser = message.role == ChatRole.USER
    val style = MaterialTheme.typography.bodyMedium
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val availableWidthPx = with(density) { (320.dp - 20.dp).roundToPx() }

    val showExpandButton = remember(message.text, availableWidthPx) {
        val layout = textMeasurer.measure(
            text = AnnotatedString(message.text),
            style = style,
            constraints = Constraints(maxWidth = availableWidthPx)
        )
        layout.lineCount > 6
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                SelectionContainer {
                    Text(
                        text = message.text,
                        style = style,
                        maxLines = if (showExpandButton) 6 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (showExpandButton) {
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(
                        onClick = { onExpand(message.text) },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.height(24.dp)
                    ) {
                        Text("Expand", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
