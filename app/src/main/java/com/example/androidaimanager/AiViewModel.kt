package com.example.androidaimanager

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

enum class ChatRole { USER, BOT, SYSTEM }
enum class AiMode { CHAT, EXECUTE }

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val text: String
)

data class AiModelInfo(
    val id: String,
    val name: String,
    val sizeDesc: String,
    val fileName: String,
    val url: String,
    val isDownloaded: Boolean = false,
    val downloadProgress: Float = 0f,
    val isDownloading: Boolean = false
)

class AiViewModel(application: Application) : AndroidViewModel(application) {

    private val chatHistoryManager = ChatHistoryManager(application)
    private val userSkillsManager = UserSkillsManager(application)
    private val logsFile = File(application.filesDir, "pocketmind_logs.txt")
    private val prefs = application.getSharedPreferences("pocketmind_prefs", Context.MODE_PRIVATE)

    private val _chatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chatMessages: StateFlow<List<ChatMessage>> = _chatMessages

    private val _allChats = MutableStateFlow<List<ChatSession>>(emptyList())
    val allChats: StateFlow<List<ChatSession>> = _allChats

    private var currentSession: ChatSession = ChatSession()

    private val _pendingCommand = MutableStateFlow<String?>(null)
    val pendingCommand: StateFlow<String?> = _pendingCommand

    private val _logList = MutableStateFlow<List<String>>(emptyList())
    val logList: StateFlow<List<String>> = _logList

    private val _isAiReady = MutableStateFlow(false)
    val isAiReady: StateFlow<Boolean> = _isAiReady

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating

    private val _currentMode = MutableStateFlow(AiMode.CHAT)
    val currentMode: StateFlow<AiMode> = _currentMode

    private val _skillsList = MutableStateFlow<List<UserSkill>>(emptyList())
    val skillsList: StateFlow<List<UserSkill>> = _skillsList

    private val _isRootAvailable = MutableStateFlow(false)
    val isRootAvailable: StateFlow<Boolean> = _isRootAvailable

    private val _isShizukuReady = MutableStateFlow(false)
    val isShizukuReady: StateFlow<Boolean> = _isShizukuReady

    private val _availableModels = MutableStateFlow<List<AiModelInfo>>(
        listOf(
            AiModelInfo(
                id = "qwen_0.5b",
                name = "Qwen 2.5 (0.5B) — Маленькая",
                sizeDesc = "~350 МБ (Быстрая, для слабых устройств)",
                fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"
            ),
            AiModelInfo(
                id = "qwen_1.5b",
                name = "Qwen 2.5 (1.5B) — Средняя",
                sizeDesc = "~980 МБ (Оптимальный баланс ума и скорости)",
                fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                url = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"
            ),
            AiModelInfo(
                id = "qwen_3b",
                name = "Qwen 2.5 (3B) — Большая",
                sizeDesc = "~1.9 ГБ (Высокая точность, требует 4+ ГБ RAM)",
                fileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
                url = "https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf"
            )
        )
    )
    val availableModels: StateFlow<List<AiModelInfo>> = _availableModels

    private var currentDir: String = "/storage/emulated/0"
    private val stopRequested = AtomicBoolean(false)
    private var generationJob: Job? = null
    private var downloadJob: Job? = null

    private var currentGenerationId = 0
    private var generatingSessionId: String? = null

    private var hasRoot = false
    private var shizukuReady = false

    init {
        try {
            loadLogsFromFile()
            addLog("[App] =============================")
            addLog("[App] PocketMind started")
            System.loadLibrary("native-lib")
            if (!File(currentDir).canExecute()) currentDir = getApplication<Application>().filesDir.absolutePath

            hasRoot = checkRoot()
            _isRootAvailable.value = hasRoot
            addLog("[App] Root available: ${if (hasRoot) "YES" else "NO"}")

            initShizuku()
            updateModelStatuses()
            tryAutoLoadAnyModel()
            loadHistoryAndStartNewChat()
            
            viewModelScope.launch { _skillsList.value = userSkillsManager.getAllSkills() }
        } catch (e: Throwable) {
            addLog("[App] FATAL: ${e.localizedMessage}")
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            stopGeneration()
            freeModelNative()
            addLog("[App] Native model released in onCleared")
        } catch (e: Throwable) {
            addLog("[App] Error releasing model: ${e.localizedMessage}")
        }
    }

    fun setMode(mode: AiMode) {
        _currentMode.value = mode
        addLog("[UI] Switched to ${mode.name} mode")
    }

    private fun updateModelStatuses() {
        val filesDir = getApplication<Application>().filesDir
        val updated = _availableModels.value.map { model ->
            val file = File(filesDir, model.fileName)
            model.copy(isDownloaded = file.exists() && file.length() > 0L)
        }
        _availableModels.value = updated
    }

    private fun tryAutoLoadAnyModel() {
        val filesDir = getApplication<Application>().filesDir
        val lastFile = prefs.getString("last_model_file", null)

        val lastDownloaded = lastFile?.let { f ->
            _availableModels.value.find {
                it.fileName == f && File(filesDir, it.fileName).let { file -> file.exists() && file.length() > 0 }
            }
        }
        val target = lastDownloaded
            ?: _availableModels.value.find { File(filesDir, it.fileName).exists() }

        if (target != null) {
            addLog("[App] Auto-loading model: ${target.fileName}")
            loadModel(target.fileName)
        } else {
            addLog("[App] No models downloaded yet. Please download a model from the menu.")
            _isAiReady.value = false
        }
    }

    fun downloadModel(modelId: String) {
        val model = _availableModels.value.find { it.id == modelId } ?: return
        if (model.isDownloading) return

        downloadJob?.cancel()
        downloadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                updateModelState(modelId, isDownloading = true, progress = 0f)
                addLog("[App] Starting download: ${model.name}")

                val url = URL(model.url)
                val connection = url.openConnection() as HttpURLConnection
                connection.connect()

                val fileLength = connection.contentLength
                val outputFile = File(getApplication<Application>().filesDir, model.fileName)
                val input = connection.inputStream
                val output = FileOutputStream(outputFile)

                val data = ByteArray(8192)
                var total: Long = 0
                var count: Int

                while (input.read(data).also { count = it } != -1) {
                    if (!isActive) {
                        input.close()
                        output.close()
                        return@launch
                    }
                    total += count.toLong()
                    if (fileLength > 0) {
                        val progress = total.toFloat() / fileLength.toFloat()
                        updateModelState(modelId, isDownloading = true, progress = progress)
                    }
                    output.write(data, 0, count)
                }

                output.flush()
                output.close()
                input.close()

                addLog("[App] Model downloaded successfully: ${model.fileName}")
                updateModelState(modelId, isDownloaded = true, isDownloading = false, progress = 1f)
                loadModel(model.fileName)

            } catch (e: Exception) {
                addLog("[App] Download error: ${e.localizedMessage}")
                updateModelState(modelId, isDownloading = false, progress = 0f)
            }
        }
    }

    private fun updateModelState(modelId: String, isDownloaded: Boolean? = null, isDownloading: Boolean? = null, progress: Float? = null) {
        _availableModels.value = _availableModels.value.map { m ->
            if (m.id == modelId) {
                m.copy(
                    isDownloaded = isDownloaded ?: m.isDownloaded,
                    isDownloading = isDownloading ?: m.isDownloading,
                    downloadProgress = progress ?: m.downloadProgress
                )
            } else m
        }
    }

    fun deleteModel(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(getApplication<Application>().filesDir, fileName)
            if (file.exists()) {
                file.delete()
                addLog("[App] Deleted model file: $fileName")
                if (prefs.getString("last_model_file", null) == fileName) {
                    prefs.edit().remove("last_model_file").apply()
                }
                if (_isAiReady.value) {
                    freeModelNative()
                    _isAiReady.value = false
                }
                updateModelStatuses()
            }
        }
    }

    fun loadModel(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val modelFile = File(getApplication<Application>().filesDir, fileName)
            if (!modelFile.exists() || modelFile.length() == 0L) {
                addLog("[App] Cannot load model: file not found or empty.")
                _isAiReady.value = false
                return@launch
            }

            val sizeMB = modelFile.length() / (1024 * 1024)
            addLog("[App] Loading Model: ${modelFile.name} ($sizeMB MB)")

            _isAiReady.value = try {
                val success = initModelNative(modelFile.absolutePath)
                if (success) {
                    prefs.edit().putString("last_model_file", fileName).apply()
                    addLog("[App] Model initialized successfully")
                } else addLog("[App] Model init failed")
                success
            } catch (e: Throwable) {
                addLog("[App] Native init error: ${e.localizedMessage}")
                false
            }
        }
    }

    private fun loadLogsFromFile() {
        if (logsFile.exists()) {
            try {
                _logList.value = logsFile.readLines().takeLast(500)
            } catch (e: Exception) { /* ignore */ }
        }
    }

    private fun loadHistoryAndStartNewChat() {
        viewModelScope.launch {
            _allChats.value = chatHistoryManager.getAllSessions().filter { it.messages.isNotEmpty() }
            startNewChat()
        }
    }

    fun startNewChat() {
        stopGeneration()
        currentSession = ChatSession()
        _chatMessages.value = emptyList()
    }

    fun loadChat(sessionId: String) {
        stopGeneration()
        val session = _allChats.value.find { it.id == sessionId } ?: return
        currentSession = session
        _chatMessages.value = session.messages.toList()
        addLog("[UI] Loaded chat: ${session.title}")
    }

    fun deleteCurrentChat() {
        stopGeneration()
        viewModelScope.launch {
            chatHistoryManager.deleteSessions(listOf(currentSession.id))
            _allChats.value = _allChats.value.filter { it.id != currentSession.id }
            addLog("[UI] Chat deleted: ${currentSession.title}")
            startNewChat()
        }
    }

    fun deleteSelectedChats(ids: List<String>) {
        stopGeneration()
        viewModelScope.launch {
            chatHistoryManager.deleteSessions(ids)
            _allChats.value = _allChats.value.filter { it.id !in ids }
            addLog("[UI] Deleted ${ids.size} chats")
            if (currentSession.id in ids) startNewChat()
        }
    }

    fun deleteAllChats() {
        stopGeneration()
        viewModelScope.launch {
            chatHistoryManager.clearAllSessions()
            _allChats.value = emptyList()
            addLog("[UI] All chats deleted")
            startNewChat()
        }
    }

    fun clearLogs() {
        _logList.value = emptyList()
        if (logsFile.exists()) logsFile.delete()
        addLog("[App] Logs cleared by user")
    }

    fun confirmCommand() {
        val cmd = _pendingCommand.value ?: return
        _pendingCommand.value = null
        viewModelScope.launch(Dispatchers.IO) {
            addLog("[Shell] Executing approved command: $cmd")
            updateLastBotMessage("Executing: $cmd", currentSession.id)
            if (cmd.trim().startsWith("http ", ignoreCase = true)) {
                executeHttpInternal(cmd.trim())
            } else {
                val result = executeShellCommandInternal(cmd)
                addLog("[Shell] Output:\n$result")
                appendMessage(ChatRole.BOT, result)
            }
        }
    }

    fun cancelCommand() {
        addLog("[Shell] Command cancelled by user: ${_pendingCommand.value}")
        _pendingCommand.value = null
        updateLastBotMessage("Command execution cancelled by user.", currentSession.id)
    }

    private fun checkRoot(): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val output = reader.readLine() ?: ""
            process.waitFor(2, TimeUnit.SECONDS)
            output.contains("uid=0")
        } catch (e: Exception) { false }
    }

    private fun initShizuku() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    shizukuReady = true
                    _isShizukuReady.value = true
                    addLog("[App] Shizuku available: YES")
                } else {
                    addLog("[App] Shizuku available: NO (requesting permission)")
                    Shizuku.addRequestPermissionResultListener { req, grant ->
                        if (req == 1001) {
                            shizukuReady = grant == PackageManager.PERMISSION_GRANTED
                            _isShizukuReady.value = shizukuReady
                            addLog("[App] Shizuku permission result: $shizukuReady")
                        }
                    }
                    Shizuku.requestPermission(1001)
                }
            } else {
                addLog("[App] Shizuku available: NO (not running)")
            }
        } catch (e: Throwable) {
            addLog("[App] Shizuku init failed: ${e.localizedMessage}")
        }
    }

    fun processCommand(input: String) {
        val trimmedInput = input.trim()
        if (trimmedInput.isEmpty() || _isGenerating.value) return

        addLog("[User] $trimmedInput")
        appendMessage(ChatRole.USER, trimmedInput)

        // Direct execution escape hatch (e.g. "!ls -la")
        if (trimmedInput.startsWith("!")) {
            val directCmd = trimmedInput.substring(1).trim()
            if (directCmd.isNotEmpty()) {
                handleShell(directCmd, "[Direct Exec]")
                return
            }
        }

        sendPromptToLlama(trimmedInput)
    }

    fun runSkillDirect(skillName: String, args: String) {
        val skill = _skillsList.value.find { it.name == skillName }
        if (skill == null) {
            appendMessage(ChatRole.BOT, "Skill '$skillName' not found.")
            return
        }
        val baseCmd = skill.config.optString("command", "")
        val finalCmd = if (args.isNotBlank()) "$baseCmd $args" else baseCmd
        
        addLog("[Skills] Running skill from UI: $skillName")
        handleShell(finalCmd, "[Skill Exec]")
    }

    private suspend fun buildPrompt(userInput: String): String {
        val privilegeText = when {
            hasRoot -> "ROOT=YES SHIZUKU=YES"
            shizukuReady -> "ROOT=NO SHIZUKU=YES"
            else -> "ROOT=NO SHIZUKU=NO"
        }

        val historyStr = StringBuilder()
        if (_currentMode.value == AiMode.CHAT) {
            val history = _chatMessages.value
                .filter { it.role == ChatRole.USER || it.role == ChatRole.BOT }
                .dropLast(2)
                .takeLast(2)

            history.forEach { msg ->
                val role = if (msg.role == ChatRole.USER) "user" else "assistant"
                historyStr.append("<|im_start|>$role\n${msg.text}\n<|im_end|>\n")
            }
        }

        return if (_currentMode.value == AiMode.CHAT) {
            // CHAT MODE
            "<|im_start|>system\n" +
            "You are a helpful AI assistant running on an Android phone. " +
            "Answer the user's questions naturally and concisely in their language. " +
            "If the user asks you to perform a system action or execute a command, you MUST reply: 'Please switch to EXECUTE mode to run commands.' " +
            "Never give instructions for Windows, macOS, or desktop Linux.\n" +
            "<|im_end|>\n" +
            historyStr.toString() +
            "<|im_start|>user\n$userInput\n<|im_end|>\n<|im_start|>assistant\n"
        } else {
            // EXECUTE MODE
            "<|im_start|>system\n" +
            "You are an Android shell command generator. Privileges: $privilegeText\n" +
            "Convert the user's request into a single, valid Android/Toybox shell command.\n" +
            "Output ONLY the command. No markdown, no explanations, no conversational text.\n" +
            "Use absolute paths (e.g., /sdcard/Download) instead of 'cd' whenever possible.\n" + // <--- NEW LINE
            "If a privileged task is requested and privileges are missing, output: ERROR: Privileges required.\n" +
            "If the request is a question or impossible via shell, output: ERROR: Not a shell command.\n" +
            "<|im_end|>\n<|im_start|>user\n$userInput\n<|im_end|>\n<|im_start|>assistant\n"
        }
    }

    private fun sendPromptToLlama(userInput: String) {
        if (!_isAiReady.value || _isGenerating.value) return
        _isGenerating.value = true
        stopRequested.set(false)

        currentGenerationId++
        val myGenerationId = currentGenerationId
        val targetSessionId = currentSession.id
        generatingSessionId = targetSessionId

        addLog("[AI] Generating response (ID: $myGenerationId)...")
        appendMessage(ChatRole.BOT, "...")

        generationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val formattedPrompt = buildPrompt(userInput)
                coroutineContext.ensureActive()

                val result = generateNative(formattedPrompt) { addLog(it.toString()) }

                coroutineContext.ensureActive()

                if (myGenerationId != currentGenerationId) {
                    addLog("[AI] Generation $myGenerationId ignored (superseded or stopped)")
                    return@launch
                }

                var trimmed = result.trim()
                if (trimmed == "[Stopped]") {
                    addLog("[AI] Generation halted by native engine")
                    return@launch
                }

                if (trimmed.isBlank() || trimmed == "..." || trimmed == "[...]") {
                    addLog("[AI] Model returned empty/placeholder response")
                    updateLastBotMessage("(The AI is confused or has nothing to add.)", targetSessionId)
                    return@launch
                }

                if (trimmed.startsWith("```")) {
                    val firstLineEnd = trimmed.indexOf("\n"); val lastTicks = trimmed.lastIndexOf("```")
                    if (firstLineEnd != -1 && lastTicks > firstLineEnd) trimmed = trimmed.substring(firstLineEnd, lastTicks).trim()
                }

                addLog("[AI Response] $trimmed")

                if (_currentMode.value == AiMode.EXECUTE) {
                    if (trimmed.startsWith("ERROR:")) {
                        updateLastBotMessage("Model refused: ${trimmed.removePrefix("ERROR:").trim()}", targetSessionId)
                    } else {
                        executeCommandWithLoopProtection(trimmed, targetSessionId)
                    }
                } else {
                    updateLastBotMessage(trimmed.ifBlank { "(empty response)" }, targetSessionId)
                }
            } catch (e: Exception) {
                if (myGenerationId == currentGenerationId) {
                    addLog("[AI] Generation error: ${e.localizedMessage}")
                    updateLastBotMessage("[Error]", targetSessionId)
                }
            } finally {
                if (myGenerationId == currentGenerationId) {
                    _isGenerating.value = false
                    generationJob = null
                    generatingSessionId = null
                }
            }
        }
    }

    fun stopGeneration() {
        if (!_isGenerating.value) return

        stopRequested.set(true)
        try { requestStopNative() } catch (_: Throwable) {}

        currentGenerationId++

        val sessionId = generatingSessionId
        if (sessionId != null) {
            val session = if (sessionId == currentSession.id) currentSession else _allChats.value.find { it.id == sessionId }
            if (session != null) {
                val msgIndex = session.messages.indexOfLast { it.role == ChatRole.BOT && it.text == "..." }
                if (msgIndex != -1) {
                    session.messages[msgIndex] = session.messages[msgIndex].copy(text = "[Stopped by user]")
                    if (session.id == currentSession.id) {
                        _chatMessages.value = session.messages.toList()
                    }
                    viewModelScope.launch { chatHistoryManager.saveSession(session) }
                }
            }
        }

        _isGenerating.value = false
        generationJob = null
        generatingSessionId = null

        addLog("[AI] Stop requested by user")
    }

    private fun executeCommandWithLoopProtection(cmd: String, targetSessionId: String) {
        val privilegedCommands = listOf("dumpsys", "pm ", "am ", "ps ", "top")
        if (privilegedCommands.any { cmd.contains(it, ignoreCase = true) } && !hasRoot && !shizukuReady) {
            addLog("[Security] Blocked privileged command: $cmd")
            updateLastBotMessage("Access Denied: `$cmd` requires Root or Shizuku.", targetSessionId); return
        }
        if (cmd.contains("sudo ")) {
            addLog("[Security] Blocked Linux command: $cmd")
            updateLastBotMessage("`sudo` won't work on Android.", targetSessionId); return
        }

        addLog("[AI] Proposed command: $cmd")
        updateLastBotMessage("Waiting for approval to execute:\n`$cmd`", targetSessionId)

        if (currentSession.id == targetSessionId) {
            _pendingCommand.value = cmd
        }
    }

    private suspend fun executeHttpInternal(cmd: String) = withContext(Dispatchers.IO) {
        val parts = cmd.split(" ", limit = 4)
        if (parts.size < 3) {
            val msg = "Usage: http GET <url> | http POST <url> <body>"
            addLog("[HTTP] $msg")
            appendMessage(ChatRole.BOT, msg)
            return@withContext
        }
        val method = parts[1].uppercase()
        val urlStr = parts[2]
        val body = if (parts.size > 3) parts[3] else null

        try {
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "PocketMind/1.0")
            if (body != null && method in listOf("POST", "PUT", "PATCH")) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()

            val shown = if (raw.length > 3000) raw.take(3000) + "\n...[truncated]" else raw
            addLog("[HTTP] $method $urlStr -> $code (${raw.length} bytes)")
            appendMessage(ChatRole.BOT, "HTTP $code\n$shown")
        } catch (e: Exception) {
            addLog("[HTTP] Error: ${e.localizedMessage}")
            appendMessage(ChatRole.BOT, "HTTP error: ${e.localizedMessage}")
        }
    }

    private fun handleShell(command: String, logPrefix: String) {
        addLog("$logPrefix Proposed: $command")
        updateLastBotMessage("Waiting for approval to execute:\n`$command`", currentSession.id); _pendingCommand.value = command
    }

    fun addSkillDirect(name: String, cmd: String) {
        viewModelScope.launch {
            userSkillsManager.addSkill(UserSkill(name, "Shell command skill", "shell", JSONObject().put("command", cmd)))
            _skillsList.value = userSkillsManager.getAllSkills()
            addLog("[Skills] Added skill: $name -> $cmd")
            appendMessage(ChatRole.BOT, "Skill '$name' saved successfully.")
        }
    }

    fun deleteSkillDirect(name: String) {
        viewModelScope.launch {
            userSkillsManager.deleteSkill(name)
            _skillsList.value = userSkillsManager.getAllSkills()
            addLog("[Skills] Deleted skill: $name")
            appendMessage(ChatRole.BOT, "Skill '$name' deleted.")
        }
    }

    private fun executeShellCommandInternal(cmd: String): String {
        return try {
            val escapedDir = currentDir.replace("'", "'\\''")
            val finalCmd = "cd '$escapedDir' && $cmd"
            val process = when {
                hasRoot -> Runtime.getRuntime().exec(arrayOf("su", "-c", finalCmd))
                shizukuReady && Shizuku.pingBinder() -> {
                    try {
                        val method = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
                        method.isAccessible = true
                        method.invoke(null, arrayOf("sh", "-c", finalCmd), null, null) as ShizukuRemoteProcess
                    } catch (e: Exception) { Runtime.getRuntime().exec(arrayOf("sh", "-c", finalCmd)) }
                }
                else -> Runtime.getRuntime().exec(arrayOf("sh", "-c", finalCmd))
            }

            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val errorReader = BufferedReader(InputStreamReader(process.errorStream))
            val output = StringBuilder()
            var errCount = 0
            var totalChars = 0

            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                reader.close(); errorReader.close()
                addLog("[Shell] Command timed out: $cmd")
                return "Command timed out after 5 seconds."
            }

            var line: String? = reader.readLine()
            while (line != null) {
                if (totalChars > 3000) break
                output.append(line).append("\n")
                totalChars += line.length
                line = reader.readLine()
            }

            var errLine: String? = errorReader.readLine()
            while (errLine != null) {
                if (errCount < 10) {
                    output.append("[Err] ").append(errLine).append("\n")
                    errCount++
                }
                errLine = errorReader.readLine()
            }

            val exitCode = process.exitValue()
            when {
                exitCode != 0 && output.isBlank() -> "Command failed (exit $exitCode)"
                output.isBlank() -> "Command executed successfully, but returned no output (e.g., the folder is empty)." // <--- NEW MESSAGE
                else -> {
                    val res = output.toString().trim()
                    if (totalChars > 3000) "$res\n\n...[Output truncated at 3000 chars to prevent OOM]" else res
                }
            }
        } catch (e: Exception) {
            addLog("[Shell] Execution error: ${e.localizedMessage}")
            "Execution error: ${e.localizedMessage}"
        }
    }

    private fun appendMessage(role: ChatRole, text: String): String {
        val msg = ChatMessage(role = role, text = text)
        _chatMessages.value = _chatMessages.value + msg
        currentSession.messages.add(msg)

        if (currentSession.messages.size == 1 && role == ChatRole.USER) {
            currentSession.title = text.take(30) + if (text.length > 30) "..." else ""
            _allChats.value = listOf(currentSession) + _allChats.value.filter { it.id != currentSession.id }
            viewModelScope.launch { chatHistoryManager.saveSession(currentSession) }
        } else {
            viewModelScope.launch { chatHistoryManager.saveSession(currentSession) }
        }
        return msg.id
    }

    private fun updateLastBotMessage(text: String, targetSessionId: String) {
        if (currentSession.id != targetSessionId) return

        val list = _chatMessages.value.toMutableList()
        val idx = list.indexOfLast { it.role == ChatRole.BOT }
        if (idx >= 0) {
            list[idx] = list[idx].copy(text = text)
            _chatMessages.value = list
            currentSession.messages.clear(); currentSession.messages.addAll(list)
            viewModelScope.launch { chatHistoryManager.saveSession(currentSession) }
        }
    }

    @Synchronized
    private fun addLog(logText: String) {
        val current = _logList.value
        val updated = if (current.size > 500) current.takeLast(400) + logText else current + logText
        _logList.value = updated
        viewModelScope.launch(Dispatchers.IO) {
            try {
                logsFile.writeText(updated.joinToString("\n"))
            } catch (e: Exception) { /* ignore */ }
        }
    }

    external fun initModelNative(modelPath: String): Boolean
    external fun generateNative(prompt: String, logListener: (Any) -> Unit): String
    external fun requestStopNative()
    external fun freeModelNative()
}
