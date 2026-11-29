package com.say.terrariamobileserver.runtime

import com.say.terrariamobileserver.service.ConsoleEntry
import com.say.terrariamobileserver.service.InteractiveServerEngine
import com.say.terrariamobileserver.worlds.WorldFileRules
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Versioned contract that the independently supplied JNI library must implement. */
data class NativeEngineInfo(
    val apiVersion: Int,
    val abi: String,
    val engineVersion: String,
    val serverReady: Boolean
)

data class NativeEngineOutput(val stream: String, val text: String, val timestampMillis: Long = System.currentTimeMillis())
data class NativeEngineExit(val exitCode: Int, val reason: String? = null)

enum class EngineLifecycleStatus { STARTING, RUNNING, STOPPING, STOPPED, CRASHED, FAILED }
data class EngineLifecycleEvent(val status: EngineLifecycleStatus, val reason: String? = null)

/** JNI boundary. Native implementation must keep the world read/write in place and never shell out. */
interface NativeEngineBridge {
    fun probe(): NativeEngineInfo?
    fun start(worldPath: String, port: Int, maxPlayers: Int, password: String, callbacks: Callbacks): Int
    fun stop(): Int
    fun sendCommand(command: String): Int

    interface Callbacks {
        fun onOutput(stream: String, text: String)
        fun onExit(exitCode: Int, reason: String?)
    }
}

/**
 * Android in-process JNI adapter. It stays unavailable unless the integrator explicitly attests
 * that the packaged library's provenance, license and ABI were checked, and the native handshake
 * agrees with this bridge contract. Merely finding/loading a .so is not treated as verification.
 * `worldsDirectory` must be the app-private filesDir/worlds/data directory.
 */
class NativeServerEngine(
    private val worldsDirectory: File,
    private val bridge: NativeEngineBridge,
    private val integratorVerified: Boolean = false,
    private val expectedAbi: String = "arm64-v8a"
) : InteractiveServerEngine, ObservableServerEngine {
    private val lock = Any()
    private val consoleListeners = CopyOnWriteArrayList<(ConsoleEntry) -> Unit>()
    private val lifecycleListeners = CopyOnWriteArrayList<(EngineLifecycleEvent) -> Unit>()
    @Volatile private var running = false
    @Volatile private var starting = false
    @Volatile private var stopping = false

    override val isAvailable: Boolean
        get() = integratorVerified && runCatching {
            val info = bridge.probe()
            info != null && info.apiVersion == JNI_API_VERSION && info.abi == expectedAbi && info.serverReady &&
                expectedAbi == "arm64-v8a" && worldsDirectory.canonicalFile.isDirectory
        }.getOrDefault(false)

    override fun addConsoleListener(listener: (ConsoleEntry) -> Unit) { consoleListeners.addIfAbsent(listener) }
    override fun removeConsoleListener(listener: (ConsoleEntry) -> Unit) { consoleListeners.remove(listener) }
    override fun addLifecycleListener(listener: (EngineLifecycleEvent) -> Unit) { lifecycleListeners.addIfAbsent(listener) }
    override fun removeLifecycleListener(listener: (EngineLifecycleEvent) -> Unit) { lifecycleListeners.remove(listener) }

    override fun start(config: ServerConfig): EngineResult {
        synchronized(lock) {
            if (running || starting || stopping) return EngineResult.Failed("O motor já está ativo ou em transição")
            if (!isAvailable) return EngineResult.Unavailable("Biblioteca JNI ARM64 ausente, incompatível ou não verificada")
            val world = try { resolveWorld(config) } catch (e: Exception) {
                return EngineResult.Failed(safeText(e.message ?: "Mundo inválido"))
            }
            starting = true
            notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.STARTING))
            val rc = try {
                bridge.start(world.path, config.port, config.maxPlayers, config.password, callbacks)
            } catch (e: Exception) {
                starting = false
                notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.FAILED, safeText(e.message ?: e.javaClass.simpleName)))
                return EngineResult.Failed("Falha JNI ao iniciar: ${safeText(e.message ?: e.javaClass.simpleName)}")
            }
            starting = false
            if (rc != 0) {
                notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.FAILED, "O motor recusou a inicialização (código $rc)"))
                return EngineResult.Failed("O motor recusou a inicialização (código $rc)")
            }
            running = true
            notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.RUNNING))
            return EngineResult.Success
        }
    }

    override fun stop(): EngineResult {
        synchronized(lock) {
            if (!running && !starting) return EngineResult.Success
            stopping = true
            notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.STOPPING))
            val rc = try { bridge.stop() } catch (e: Exception) {
                stopping = false
                notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.FAILED, safeText(e.message ?: e.javaClass.simpleName)))
                return EngineResult.Failed("Falha JNI ao parar: ${safeText(e.message ?: e.javaClass.simpleName)}")
            }
            stopping = false
            if (rc != 0) {
                notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.FAILED, "O motor não confirmou a parada (código $rc)"))
                return EngineResult.Failed("O motor não confirmou a parada (código $rc)")
            }
            running = false
            notifyLifecycle(EngineLifecycleEvent(EngineLifecycleStatus.STOPPED))
            return EngineResult.Success
        }
    }

    override fun sendConsoleCommand(command: String): EngineResult {
        if (command.length !in 1..MAX_COMMAND_CHARS || command.any { it == '\n' || it == '\r' || it == '\u0000' || (it.isISOControl() && it != '\t') }) {
            return EngineResult.Failed("Comando de console inválido")
        }
        if (!running || stopping) return EngineResult.Failed("Servidor não está em execução")
        return try {
            val rc = bridge.sendCommand(command)
            if (rc == 0) EngineResult.Success else EngineResult.Failed("O motor recusou o comando (código $rc)")
        } catch (e: Exception) {
            EngineResult.Failed("Falha JNI ao enviar comando: ${safeText(e.message ?: e.javaClass.simpleName)}")
        }
    }

    private fun resolveWorld(config: ServerConfig): File {
        require(config.worldName.matches(SAFE_WORLD_ID)) { "ID de mundo inválido" }
        require(config.port in 1..65535) { "Porta inválida" }
        require(config.maxPlayers in 1..255) { "Limite de jogadores inválido" }
        require(config.password.length <= 64 && config.password.none { it.isISOControl() }) { "Senha inválida" }
        val root = worldsDirectory.canonicalFile
        require(root.isDirectory) { "Diretório privado de mundos ausente" }
        val world = File(root, "${config.worldName}.wld").canonicalFile
        require(world.parentFile == root && world.isFile) { "Mundo ausente ou fora do armazenamento privado" }
        WorldFileRules.validateWorldFile(world)
        return world
    }

    private val callbacks = object : NativeEngineBridge.Callbacks {
        override fun onOutput(stream: String, text: String) {
            val entry = ConsoleEntry(safeText(stream).take(16), safeText(text).take(MAX_OUTPUT_CHARS), System.currentTimeMillis())
            consoleListeners.forEach { listener -> runCatching { listener(entry) } }
        }

        override fun onExit(exitCode: Int, reason: String?) {
            synchronized(lock) {
                running = false
                starting = false
                stopping = false
                val unexpected = exitCode != 0
                notifyLifecycle(EngineLifecycleEvent(
                    if (unexpected) EngineLifecycleStatus.CRASHED else EngineLifecycleStatus.STOPPED,
                    safeText(reason ?: if (unexpected) "Motor encerrou inesperadamente (código $exitCode)" else "")
                ))
            }
        }
    }

    private fun notifyLifecycle(event: EngineLifecycleEvent) {
        lifecycleListeners.forEach { listener -> runCatching { listener(event) } }
    }

    private fun safeText(value: String) = value.replace(Regex("[\\r\\n\\u0000]"), " ").take(240)

    companion object {
        const val JNI_API_VERSION = 1
        private const val MAX_COMMAND_CHARS = 1024
        private const val MAX_OUTPUT_CHARS = 4096
        private val SAFE_WORLD_ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}

/** State callbacks are the source of truth for asynchronous native exits. */
interface ObservableServerEngine {
    fun addLifecycleListener(listener: (EngineLifecycleEvent) -> Unit)
    fun removeLifecycleListener(listener: (EngineLifecycleEvent) -> Unit)
}

/** Explicit JNI implementation target for the separately supplied ARM64 library. */
class JniNativeEngineBridge private constructor() : NativeEngineBridge {
    private external fun nativeApiVersion(): Int
    private external fun nativeAbi(): String
    private external fun nativeServerReady(): Boolean
    private external fun nativeStart(worldPath: String, port: Int, maxPlayers: Int, password: String, callbacks: NativeEngineBridge.Callbacks): Int
    private external fun nativeStop(): Int
    private external fun nativeSendCommand(command: String): Int

    override fun probe(): NativeEngineInfo = NativeEngineInfo(nativeApiVersion(), nativeAbi(), "jni", nativeServerReady())
    override fun start(worldPath: String, port: Int, maxPlayers: Int, password: String, callbacks: NativeEngineBridge.Callbacks) = nativeStart(worldPath, port, maxPlayers, password, callbacks)
    override fun stop() = nativeStop()
    override fun sendCommand(command: String) = nativeSendCommand(command)

    companion object {
        /** Loading is optional; absent library remains a blocked state and never falls back to a process. */
        fun load(libraryName: String = "terraria_engine"): NativeEngineBridge? = runCatching {
            require(libraryName.matches(Regex("[A-Za-z0-9_]{1,64}")))
            System.loadLibrary(libraryName)
            JniNativeEngineBridge()
        }.getOrNull()
    }
}
