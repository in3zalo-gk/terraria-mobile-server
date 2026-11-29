package com.say.terrariamobileserver.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.say.terrariamobileserver.runtime.EngineLifecycleEvent
import com.say.terrariamobileserver.runtime.EngineLifecycleStatus
import com.say.terrariamobileserver.runtime.ObservableServerEngine
import com.say.terrariamobileserver.runtime.EngineResult
import com.say.terrariamobileserver.runtime.ServerConfig
import com.say.terrariamobileserver.runtime.ServerEngine
import com.say.terrariamobileserver.runtime.UnconfiguredServerEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

/** Integration point for an independently verified Android-compatible server engine. */
object ServerEngineProvider {
    @Volatile
    var factory: (Context) -> ServerEngine = { UnconfiguredServerEngine }
        private set

    fun create(context: Context): ServerEngine = factory(context.applicationContext)

    /** Register only after the native artifact's provenance, license and supported ABI are verified. */
    @Synchronized
    fun installVerified(factory: (Context) -> ServerEngine) { this.factory = factory }

    fun isAvailable(context: Context): Boolean = runCatching { create(context).isAvailable }.getOrDefault(false)
}

enum class HostingStatus { BLOCKED, STOPPED, STARTING, RUNNING, STOPPING, FAILED }

data class ConsoleEntry(val stream: String, val text: String, val timestampMillis: Long)
data class HostingUiState(
    val status: HostingStatus = HostingStatus.BLOCKED,
    val reason: String = "Nenhum runtime Android verificado foi integrado.",
    val consoleAvailable: Boolean = false,
    val output: List<ConsoleEntry> = emptyList()
) {
    val isActive: Boolean get() = status == HostingStatus.STARTING || status == HostingStatus.RUNNING || status == HostingStatus.STOPPING
}

/** Implemented by a future engine that provides actual output and accepts console input. */
interface InteractiveServerEngine : ServerEngine {
    fun addConsoleListener(listener: (ConsoleEntry) -> Unit)
    fun removeConsoleListener(listener: (ConsoleEntry) -> Unit)
    fun sendConsoleCommand(command: String): EngineResult
}

object HostingStateStore {
    private const val MAX_LOG_ENTRIES = 500
    private val mutable = MutableStateFlow(HostingUiState())
    val state: StateFlow<HostingUiState> = mutable.asStateFlow()
    internal fun update(value: HostingUiState) { mutable.value = value }
    internal fun append(entry: ConsoleEntry) {
        mutable.update { state -> state.copy(output = (state.output + entry).takeLast(MAX_LOG_ENTRIES)) }
    }
    internal fun current(): HostingUiState = mutable.value
}

/** Foreground host lifecycle; refuses to start unless an injected engine reports available. */
class HostingService : Service() {
    private val worker = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "terraria-host-service") }
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var engine: ServerEngine? = null
    @Volatile private var consoleListener: ((ConsoleEntry) -> Unit)? = null
    @Volatile private var lifecycleListener: ((EngineLifecycleEvent) -> Unit)? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startHost(intent, startId)
            ACTION_STOP -> stopHost(startId)
            ACTION_CONSOLE -> sendCommand(intent.getStringExtra(EXTRA_COMMAND).orEmpty())
            else -> stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    private fun startHost(intent: Intent, startId: Int) {
        if (HostingStateStore.current().isActive) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            HostingStateStore.update(HostingUiState(HostingStatus.BLOCKED, "Permita notificações para iniciar o servidor."))
            stopSelfResult(startId)
            return
        }
        ensureNotificationChannel()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification("Verificando runtime…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification("Verificando runtime…"))
        }
        val world = intent.getStringExtra(EXTRA_WORLD).orEmpty()
        val port = intent.getIntExtra(EXTRA_PORT, -1)
        val players = intent.getIntExtra(EXTRA_PLAYERS, -1)
        if (!world.matches(Regex("[A-Za-z0-9_-]{1,64}")) || port !in 1..65535 || players !in 1..255) {
            rejectStart(HostingStatus.FAILED, "Configuração inválida; servidor não iniciado.", startId)
            return
        }
        val candidate = runCatching { ServerEngineProvider.create(this) }.getOrElse {
            rejectStart(HostingStatus.BLOCKED, "Não foi possível carregar o runtime integrado.", startId)
            return
        }
        if (!candidate.isAvailable) {
            rejectStart(HostingStatus.BLOCKED, "Runtime Android/ARM64 ausente ou não verificado.", startId)
            return
        }

        engine = candidate
        updateNotification("Preparando servidor…")
        HostingStateStore.update(HostingUiState(HostingStatus.STARTING, "Inicializando runtime verificado…", candidate is InteractiveServerEngine))
        if (candidate is InteractiveServerEngine) {
            val listener: (ConsoleEntry) -> Unit = { entry -> appendOutput(entry) }
            consoleListener = listener
            candidate.addConsoleListener(listener)
        }
        if (candidate is ObservableServerEngine) {
            val listener: (EngineLifecycleEvent) -> Unit = { event ->
                mainHandler.post {
                    if (engine === candidate) handleEngineLifecycle(candidate, event)
                }
            }
            lifecycleListener = listener
            candidate.addLifecycleListener(listener)
        }
        worker.execute {
            val result = runCatching { candidate.start(ServerConfig(world, port, players, password = "")) }
                .getOrElse { EngineResult.Failed("Falha ao iniciar: ${safeText(it.message ?: it.javaClass.simpleName)}") }
            when (result) {
                EngineResult.Success -> {
                    HostingStateStore.update(HostingStateStore.current().copy(status = HostingStatus.RUNNING, reason = "Servidor iniciado pelo runtime integrado."))
                    updateNotification("Servidor Terraria em execução")
                }
                is EngineResult.Unavailable -> failHost(result.reason)
                is EngineResult.Failed -> failHost(result.reason)
            }
        }
    }

    private fun rejectStart(status: HostingStatus, reason: String, startId: Int) {
        HostingStateStore.update(HostingUiState(status, reason))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }

    private fun stopHost(startId: Int) {
        val active = engine
        if (active == null) {
            HostingStateStore.update(HostingUiState(HostingStatus.STOPPED, "Servidor parado."))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return
        }
        HostingStateStore.update(HostingStateStore.current().copy(status = HostingStatus.STOPPING, reason = "Solicitando parada segura…"))
        worker.execute {
            val result = runCatching { active.stop() }
                .getOrElse { EngineResult.Failed("Falha ao parar: ${safeText(it.message ?: it.javaClass.simpleName)}") }
            when (result) {
                EngineResult.Success -> {
                    detachConsole(active)
                    detachLifecycle(active)
                    engine = null
                    HostingStateStore.update(HostingUiState(HostingStatus.STOPPED, "Servidor parado."))
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                }
                is EngineResult.Unavailable -> failHost(result.reason)
                is EngineResult.Failed -> failHost(result.reason)
            }
        }
    }

    private fun sendCommand(command: String) {
        val interactive = engine as? InteractiveServerEngine ?: return
        if (HostingStateStore.current().status != HostingStatus.RUNNING) return
        worker.execute {
            val result = runCatching { interactive.sendConsoleCommand(command) }
                .getOrElse { EngineResult.Failed("Falha ao enviar comando: ${safeText(it.message ?: it.javaClass.simpleName)}") }
            if (result is EngineResult.Failed) appendOutput(ConsoleEntry("SYSTEM", result.reason, System.currentTimeMillis()))
        }
    }

    private fun handleEngineLifecycle(active: ServerEngine, event: EngineLifecycleEvent) {
        when (event.status) {
            EngineLifecycleStatus.CRASHED, EngineLifecycleStatus.FAILED -> failHost(event.reason ?: "O motor nativo falhou.")
            EngineLifecycleStatus.STOPPED -> if (HostingStateStore.current().status == HostingStatus.RUNNING) {
                detachConsole(active)
                detachLifecycle(active)
                engine = null
                HostingStateStore.update(HostingUiState(HostingStatus.STOPPED, event.reason ?: "O motor encerrou."))
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> Unit
        }
    }

    private fun appendOutput(entry: ConsoleEntry) {
        val safe = entry.copy(stream = safeText(entry.stream).take(16), text = safeText(entry.text).take(4096))
        HostingStateStore.append(safe)
    }

    private fun failHost(reason: String) {
        engine?.let { active ->
            detachConsole(active)
            detachLifecycle(active)
        }
        engine = null
        HostingStateStore.update(HostingStateStore.current().copy(status = HostingStatus.FAILED, reason = safeText(reason).take(240), consoleAvailable = false))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun detachConsole(active: ServerEngine) {
        val interactive = active as? InteractiveServerEngine ?: return
        consoleListener?.let(interactive::removeConsoleListener)
        consoleListener = null
    }

    private fun detachLifecycle(active: ServerEngine) {
        val observable = active as? ObservableServerEngine ?: return
        lifecycleListener?.let(observable::removeLifecycleListener)
        lifecycleListener = null
    }

    override fun onDestroy() {
        engine?.let { active ->
            detachConsole(active)
            detachLifecycle(active)
            runCatching { worker.execute { runCatching { active.stop() } } }
        }
        worker.shutdown()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Servidor Terraria", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Terraria Mobile Server")
            .setContentText(text)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification(text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(text))
    }

    private fun safeText(value: String): String = value.replace(Regex("[\\r\\n\\u0000]"), " ")

    companion object {
        private const val CHANNEL_ID = "terraria_server"
        private const val NOTIFICATION_ID = 41
        private const val MAX_LOG_ENTRIES = 500
        private const val ACTION_START = "com.say.terrariamobileserver.action.START"
        private const val ACTION_STOP = "com.say.terrariamobileserver.action.STOP"
        private const val ACTION_CONSOLE = "com.say.terrariamobileserver.action.CONSOLE"
        private const val EXTRA_WORLD = "world"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_PLAYERS = "players"
        private const val EXTRA_COMMAND = "command"

        fun start(context: Context, world: String, port: Int, maxPlayers: Int) {
            val intent = Intent(context, HostingService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_WORLD, world).putExtra(EXTRA_PORT, port).putExtra(EXTRA_PLAYERS, maxPlayers)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent) else context.startService(intent)
        }

        fun stop(context: Context) { context.startService(Intent(context, HostingService::class.java).setAction(ACTION_STOP)) }
        fun sendConsoleCommand(context: Context, command: String) {
            context.startService(Intent(context, HostingService::class.java).setAction(ACTION_CONSOLE).putExtra(EXTRA_COMMAND, command))
        }
    }
}
