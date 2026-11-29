package com.say.terrariamobileserver

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.say.terrariamobileserver.service.HostingService
import com.say.terrariamobileserver.service.HostingStateStore
import com.say.terrariamobileserver.service.HostingStatus
import com.say.terrariamobileserver.service.HostingUiState
import com.say.terrariamobileserver.service.ServerEngineProvider
import com.say.terrariamobileserver.worlds.WorldStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Ink = Color(0xFFE5F0E9)
private val Forest = Color(0xFF18332A)
private val Mint = Color(0xFF8FE1B5)
private val Paper = Color(0xFF101A17)
private val Surface = Color(0xFF1A2822)
private val Muted = Color(0xFFAABBB1)

class MainActivity : ComponentActivity() {
    private lateinit var worldStorage: WorldStorage

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("server_config", MODE_PRIVATE)
        // Remove any old secret; passwords are not supported until a runtime has a safe input channel.
        prefs.edit().remove("password").apply()
        worldStorage = WorldStorage(this) { HostingStateStore.state.value.isActive }
        setContent {
            TerrariaApp(
                initialWorld = prefs.getString("world", "") ?: "",
                initialPort = prefs.getString("port", "7777") ?: "7777",
                initialPlayers = prefs.getString("players", "8") ?: "8",
                storage = worldStorage,
                isEngineAvailable = { ServerEngineProvider.isAvailable(this) },
                onSave = { world, port, players ->
                    prefs.edit().putString("world", world).putString("port", port).putString("players", players).apply()
                },
                onStart = { world, port, players -> HostingService.start(this, world, port, players) },
                onStop = { HostingService.stop(this) },
                onConsoleCommand = { HostingService.sendConsoleCommand(this, it) }
            )
        }
    }
}

private enum class Page(val title: String) { HOME("Servidor"), CONSOLE("Console"), SETTINGS("Configuração") }

@Composable
private fun TerrariaApp(
    initialWorld: String,
    initialPort: String,
    initialPlayers: String,
    storage: WorldStorage,
    isEngineAvailable: () -> Boolean,
    onSave: (String, String, String) -> Unit,
    onStart: (String, Int, Int) -> Unit,
    onStop: () -> Unit,
    onConsoleCommand: (String) -> Unit
) {
    var page by remember { mutableStateOf(Page.HOME) }
    var worldId by remember { mutableStateOf(initialWorld) }
    var port by remember { mutableStateOf(initialPort) }
    var players by remember { mutableStateOf(initialPlayers) }
    var worlds by remember { mutableStateOf(emptyList<WorldStorage.WorldInfo>()) }
    var engineAvailable by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var command by remember { mutableStateOf("") }
    val serviceState by HostingStateStore.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var pendingStart by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val request = pendingStart
        pendingStart = null
        if (!granted) {
            message = "Permita notificações para iniciar o servidor."
        } else if (request != null) {
            runCatching { onStart(request.first, request.second, request.third) }
                .onFailure { message = "Não foi possível iniciar o serviço: ${it.message}" }
        }
    }

    fun refreshWorlds() {
        scope.launch {
            worlds = runCatching { withContext(Dispatchers.IO) { storage.listWorlds() } }
                .onFailure { message = "Não foi possível listar mundos: ${it.message ?: "erro de arquivo"}" }
                .getOrDefault(emptyList())
        }
    }
    LaunchedEffect(Unit) {
        engineAvailable = withContext(Dispatchers.IO) { runCatching { isEngineAvailable() }.getOrDefault(false) }
        refreshWorlds()
    }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); message = null }
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val id = worldId.trim()
            scope.launch {
                val result = runCatching { withContext(Dispatchers.IO) { storage.importWorld(id, uri) } }
                result.onSuccess {
                    worldId = it.id
                    message = "Mundo ${it.id} importado e validado estruturalmente."
                    refreshWorlds()
                }.onFailure { message = it.message ?: "Falha ao importar o mundo." }
            }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Mint, onPrimary = Forest, secondary = Mint, background = Paper, surface = Surface, onSurface = Ink)) {
        Scaffold(
            containerColor = Paper,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                NavigationBar(containerColor = Surface) {
                    Page.entries.forEach { item ->
                        NavigationBarItem(
                            selected = page == item,
                            onClick = { page = item },
                            icon = {
                                Icon(when (item) {
                                    Page.HOME -> Icons.Default.Dashboard
                                    Page.CONSOLE -> Icons.Default.Terminal
                                    Page.SETTINGS -> Icons.Default.Settings
                                }, contentDescription = item.title)
                            },
                            label = { Text(item.title) },
                            colors = NavigationBarItemDefaults.colors(selectedIconColor = Forest, indicatorColor = Mint, selectedTextColor = Mint)
                        )
                    }
                }
            }
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).background(Forest, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.SportsEsports, null, tint = Mint)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("TERRARIA", fontSize = 11.sp, letterSpacing = 2.sp, color = Muted, fontWeight = FontWeight.Bold)
                        Text("Mobile Server", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink)
                    }
                }
                Spacer(Modifier.height(24.dp))
                when (page) {
                    Page.HOME -> HomePage(
                        worldId = worldId,
                        worldExists = worlds.any { it.id == worldId },
                        port = port,
                        players = players,
                        state = serviceState,
                        engineAvailable = engineAvailable,
                        onStart = {
                            val parsedPort = port.toIntOrNull()
                            val parsedPlayers = players.toIntOrNull()
                            if (worlds.none { it.id == worldId }) message = "Importe ou selecione um mundo .wld válido antes de iniciar."
                            else if (parsedPort == null || parsedPlayers == null) message = "Revise porta e limite de jogadores nas configurações."
                            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                pendingStart = Triple(worldId, parsedPort, parsedPlayers)
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else runCatching { onStart(worldId, parsedPort, parsedPlayers) }
                                .onFailure { message = "Não foi possível iniciar o serviço: ${it.message}" }
                        },
                        onStop = onStop,
                        goSettings = { page = Page.SETTINGS }
                    )
                    Page.CONSOLE -> ConsolePage(
                        state = serviceState,
                        command = command,
                        onCommandChange = { command = it },
                        onSend = {
                            val value = command.trim()
                            if (value.isNotEmpty() && value.length <= 1024 && value.none { it == '\n' || it == '\r' || it.isISOControl() }) {
                                onConsoleCommand(value)
                                command = ""
                            } else message = "Comando vazio, longo demais ou com caracteres inválidos."
                        }
                    )
                    Page.SETTINGS -> SettingsPage(
                        worldId = worldId,
                        onWorldId = { worldId = it.filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' }.take(64) },
                        worlds = worlds,
                        onSelectWorld = { worldId = it },
                        port = port,
                        onPort = { port = it.filter(Char::isDigit).take(5) },
                        players = players,
                        onPlayers = { players = it.filter(Char::isDigit).take(3) },
                        onImport = { importPicker.launch(arrayOf("application/octet-stream", "application/x-world", "*/*")) },
                        onRefresh = ::refreshWorlds,
                        onSave = {
                            val parsedPort = port.toIntOrNull()
                            val parsedPlayers = players.toIntOrNull()
                            when {
                                worldId.isNotBlank() && !worldId.matches(Regex("[A-Za-z0-9_-]{1,64}")) -> message = "Use um ID de mundo com letras, números, _ ou - (máx. 64)."
                                parsedPort == null || parsedPort !in 1..65535 -> message = "A porta deve estar entre 1 e 65535."
                                parsedPlayers == null || parsedPlayers !in 1..255 -> message = "Jogadores deve estar entre 1 e 255."
                                else -> { onSave(worldId.trim(), port, players); message = "Configurações salvas neste dispositivo." }
                            }
                        }
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun HomePage(
    worldId: String,
    worldExists: Boolean,
    port: String,
    players: String,
    state: HostingUiState,
    engineAvailable: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    goSettings: () -> Unit
) {
    Text("Seu servidor, sem estados inventados.", fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = Ink)
    Spacer(Modifier.height(7.dp))
    Text("O controle de execução só é liberado com runtime compatível verificado.", color = Muted, fontSize = 14.sp)
    Spacer(Modifier.height(20.dp))
    Card(colors = CardDefaults.cardColors(containerColor = Forest), shape = RoundedCornerShape(24.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val running = state.status == HostingStatus.RUNNING
                Box(Modifier.size(10.dp).background(if (running) Mint else Color(0xFFFFC66D), CircleShape))
                Spacer(Modifier.width(9.dp))
                Text(state.status.name.replace('_', ' '), color = if (running) Mint else Color(0xFFFFD99B), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            }
            Spacer(Modifier.height(17.dp))
            Text(when (state.status) {
                HostingStatus.RUNNING -> "Servidor em execução"
                HostingStatus.STARTING -> "Iniciando servidor"
                HostingStatus.STOPPING -> "Parando servidor"
                HostingStatus.STOPPED -> "Servidor parado"
                HostingStatus.FAILED -> "Falha no servidor"
                HostingStatus.BLOCKED -> "Runtime não disponível"
            }, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(7.dp))
            Text(state.reason, color = Color(0xFFD1E0D8), fontSize = 14.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(18.dp))
            if (state.isActive) {
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                    Icon(Icons.Default.Stop, null); Spacer(Modifier.width(8.dp)); Text("Parar servidor")
                }
            } else {
                Button(
                    onClick = onStart,
                    enabled = engineAvailable && state.status != HostingStatus.STARTING && worldExists,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.buttonColors(disabledContainerColor = Color(0xFF375148), disabledContentColor = Color(0xFFB9C8C0))
                ) { Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Iniciar servidor") }
            }
            if (!engineAvailable) {
                Spacer(Modifier.height(9.dp))
                Text("Bloqueado: runtime verificado ausente.", color = Color(0xFFFFD99B), fontSize = 12.sp)
            }
        }
    }
    Spacer(Modifier.height(18.dp))
    Text("CONFIGURAÇÃO", fontSize = 11.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.Bold, color = Muted)
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        InfoTile("Mundo", if (worldExists) worldId else "Nenhum importado", Icons.Default.Public, Modifier.weight(1f))
        InfoTile("Porta", port, Icons.Default.Router, Modifier.weight(1f))
    }
    Spacer(Modifier.height(10.dp))
    InfoTile("Máximo de jogadores", players, Icons.Default.People, Modifier.fillMaxWidth())
    Spacer(Modifier.height(14.dp))
    TextButton(onClick = goSettings) { Icon(Icons.Default.Tune, null); Spacer(Modifier.width(6.dp)); Text("Importar mundo ou editar parâmetros") }
}

@Composable
private fun InfoTile(title: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = Surface), shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Mint, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(12.dp))
            Column { Text(title, fontSize = 12.sp, color = Muted); Spacer(Modifier.height(3.dp)); Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink) }
        }
    }
}

@Composable
private fun ConsolePage(state: HostingUiState, command: String, onCommandChange: (String) -> Unit, onSend: () -> Unit) {
    Text("Console", fontSize = 25.sp, fontWeight = FontWeight.Bold, color = Ink)
    Spacer(Modifier.height(7.dp))
    Text("Saída e comandos do runtime, sem logs simulados.", color = Muted, fontSize = 14.sp)
    Spacer(Modifier.height(18.dp))
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF101715)), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 300.dp, max = 520.dp)) {
        if (state.output.isEmpty()) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(Color(0xFFFFC66D), CircleShape)); Spacer(Modifier.width(8.dp))
                    Text(if (state.consoleAvailable) "SEM SAÍDA" else "DESCONECTADO", color = Color(0xFFFFD99B), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                }
                Spacer(Modifier.height(20.dp))
                Text(if (state.consoleAvailable) "Aguardando saída real do motor." else "Nenhum runtime conectado. Não há saída de servidor para exibir.", color = Color(0xFFCED8D3), fontSize = 14.sp, lineHeight = 22.sp)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(14.dp), reverseLayout = false) {
                items(state.output) { line ->
                    Text("${line.stream}> ${line.text}", color = if (line.stream == "STDERR") Color(0xFFFFC6A8) else Color(0xFFCED8D3), fontSize = 12.sp, lineHeight = 17.sp)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(value = command, onValueChange = { onCommandChange(it.take(1024)) }, modifier = Modifier.fillMaxWidth(), label = { Text("Comando do servidor") }, enabled = state.status == HostingStatus.RUNNING && state.consoleAvailable, singleLine = true, shape = RoundedCornerShape(16.dp))
    Spacer(Modifier.height(8.dp))
    Button(onClick = onSend, enabled = state.status == HostingStatus.RUNNING && state.consoleAvailable && command.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Default.Send, null); Spacer(Modifier.width(8.dp)); Text("Enviar comando")
    }
    Spacer(Modifier.height(10.dp))
    Text(state.reason, color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable
private fun SettingsPage(
    worldId: String,
    onWorldId: (String) -> Unit,
    worlds: List<WorldStorage.WorldInfo>,
    onSelectWorld: (String) -> Unit,
    port: String,
    onPort: (String) -> Unit,
    players: String,
    onPlayers: (String) -> Unit,
    onImport: () -> Unit,
    onRefresh: () -> Unit,
    onSave: () -> Unit
) {
    Text("Configurações", fontSize = 25.sp, fontWeight = FontWeight.Bold, color = Ink)
    Spacer(Modifier.height(7.dp))
    Text("Importação e preferências locais do servidor.", color = Muted, fontSize = 14.sp)
    Spacer(Modifier.height(20.dp))
    OutlinedTextField(value = worldId, onValueChange = onWorldId, modifier = Modifier.fillMaxWidth(), label = { Text("ID do mundo (.wld)") }, leadingIcon = { Icon(Icons.Default.Public, null) }, singleLine = true, shape = RoundedCornerShape(16.dp), supportingText = { Text("Letras, números, _ e -. É o nome interno de arquivo, não o nome exibido no jogo.") })
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Button(onClick = onImport, enabled = worldId.matches(Regex("[A-Za-z0-9_-]{1,64}")), modifier = Modifier.weight(1f)) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("Importar .wld") }
        OutlinedButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, contentDescription = "Atualizar lista") }
    }
    Spacer(Modifier.height(8.dp))
    Text(if (worlds.isEmpty()) "Nenhum mundo importado." else "MUNDOS PRIVADOS", fontSize = 11.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Bold, color = Muted)
    worlds.forEach { info ->
        TextButton(onClick = { onSelectWorld(info.id) }, modifier = Modifier.fillMaxWidth()) {
            Icon(if (info.id == worldId) Icons.Default.CheckCircle else Icons.Default.Public, null)
            Spacer(Modifier.width(8.dp)); Text("${info.id}  ·  ${info.sizeBytes / 1024} KB")
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(value = port, onValueChange = onPort, modifier = Modifier.fillMaxWidth(), label = { Text("Porta do servidor") }, leadingIcon = { Icon(Icons.Default.Router, null) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, shape = RoundedCornerShape(16.dp), supportingText = { Text("Padrão Terraria: 7777") })
    Spacer(Modifier.height(4.dp))
    OutlinedTextField(value = players, onValueChange = onPlayers, modifier = Modifier.fillMaxWidth(), label = { Text("Máximo de jogadores") }, leadingIcon = { Icon(Icons.Default.People, null) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, shape = RoundedCornerShape(16.dp))
    Spacer(Modifier.height(18.dp))
    Button(onClick = onSave, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp), colors = ButtonDefaults.buttonColors(containerColor = Forest)) {
        Icon(Icons.Default.Save, null); Spacer(Modifier.width(8.dp)); Text("Salvar configurações")
    }
    Spacer(Modifier.height(14.dp))
    Text("Os mundos ficam no armazenamento privado. Importar substitui um arquivo existente apenas após backup automático; nenhuma alteração é feita durante o servidor ativo.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
}
