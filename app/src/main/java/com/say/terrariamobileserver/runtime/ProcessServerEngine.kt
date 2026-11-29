package com.say.terrariamobileserver.runtime

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Which pipe produced a captured process line. */
enum class ProcessOutputStream { STDOUT, STDERR }

/** Bounded, timestamped output; password and command arguments are never copied here. */
data class ProcessOutputLine(
    val stream: ProcessOutputStream,
    val text: String,
    val timestampMillis: Long = System.currentTimeMillis()
)

enum class ProcessEngineStatus { STOPPED, STARTING, RUNNING, STOPPING, CRASHED, FAILED }

data class ProcessEngineSnapshot(
    val status: ProcessEngineStatus,
    val startedAtMillis: Long?,
    val exitCode: Int?,
    val failureReason: String?,
    val recentOutput: List<ProcessOutputLine>
)

/**
 * A process controller for an externally supplied Terraria-compatible server executable.
 *
 * This class does not bundle or verify a Terraria/ARM64 runtime. `runtimeVerified` must only
 * be true after the caller has independently checked the binary, ABI, provenance and license.
 * The executable and world file are confined to the supplied private directories. No shell is
 * used. On Android, host this engine from a properly declared foreground service for sustained
 * background operation; this class itself is not an Android Service and cannot bypass OS limits.
 *
 * Output listeners run on the respective pipe-reader thread and must not block. The in-memory
 * output history is capped. Calls that wait for process termination should not run on the UI.
 */
class ProcessServerEngine(
    private val runtimeDirectory: File,
    private val worldsDirectory: File,
    private val executableName: String,
    private val runtimeVerified: Boolean = false,
    private val stopGraceMillis: Long = DEFAULT_STOP_GRACE_MILLIS,
    private val maxOutputLines: Int = DEFAULT_MAX_OUTPUT_LINES,
    private val maxOutputLineChars: Int = DEFAULT_MAX_OUTPUT_LINE_CHARS
) : ServerEngine, AutoCloseable {
    private val lock = Any()
    private val history = ArrayDeque<ProcessOutputLine>()
    private val outputListeners = CopyOnWriteArrayList<(ProcessOutputLine) -> Unit>()

    @Volatile private var currentProcess: Process? = null
    @Volatile private var currentStatus: ProcessEngineStatus = ProcessEngineStatus.STOPPED
    @Volatile private var startedAt: Long? = null
    @Volatile private var exitCode: Int? = null
    @Volatile private var failureReason: String? = null

    init {
        require(executableName.matches(SAFE_FILE_NAME) && executableName != "." && executableName != "..") {
            "Nome de executável inválido"
        }
        require(stopGraceMillis in 0..MAX_STOP_GRACE_MILLIS) { "Prazo de parada inválido" }
        require(maxOutputLines in 1..MAX_OUTPUT_LINES_LIMIT) { "Limite de histórico inválido" }
        require(maxOutputLineChars in 64..MAX_OUTPUT_LINE_CHARS_LIMIT) { "Limite de linha inválido" }
    }

    /** True only when explicitly verified by the integrator and an executable file is present. */
    override val isAvailable: Boolean
        get() = runtimeVerified && runCatching { executableFile().let { it.isFile && it.canExecute() } }.getOrDefault(false)

    fun snapshot(): ProcessEngineSnapshot = synchronized(lock) {
        ProcessEngineSnapshot(currentStatus, startedAt, exitCode, failureReason, history.toList())
    }

    fun addOutputListener(listener: (ProcessOutputLine) -> Unit) { outputListeners.addIfAbsent(listener) }
    fun removeOutputListener(listener: (ProcessOutputLine) -> Unit) { outputListeners.remove(listener) }

    /** Sends one console command to stdin; embedded line breaks and control chars are rejected. */
    fun writeStdin(command: String): EngineResult {
        if (command.length !in 1..MAX_STDIN_CHARS || command.any { it == '\n' || it == '\r' || it == '\u0000' || (it.isISOControl() && it != '\t') }) {
            return EngineResult.Failed("Comando de console inválido")
        }
        val process = currentProcess ?: return EngineResult.Failed("Servidor não está em execução")
        if (!process.isAlive || currentStatus != ProcessEngineStatus.RUNNING) {
            return EngineResult.Failed("Servidor não está em execução")
        }
        return try {
            synchronized(lock) {
                if (currentProcess !== process || !process.isAlive || currentStatus != ProcessEngineStatus.RUNNING) {
                    return EngineResult.Failed("Servidor não está em execução")
                }
                process.outputStream.bufferedWriter(Charset.forName("UTF-8")).apply {
                    write(command)
                    newLine()
                    flush()
                }
            }
            EngineResult.Success
        } catch (e: Exception) {
            EngineResult.Failed("Falha ao enviar comando ao servidor: ${safeMessage(e)}")
        }
    }

    override fun start(config: ServerConfig): EngineResult {
        synchronized(lock) {
            if (currentProcess?.isAlive == true || currentStatus == ProcessEngineStatus.STARTING || currentStatus == ProcessEngineStatus.STOPPING) {
                return EngineResult.Failed("O processo do servidor já está ativo ou em transição")
            }
            currentStatus = ProcessEngineStatus.STARTING
            startedAt = null
            exitCode = null
            failureReason = null
        }

        val launch = try {
            validateConfig(config)
            val executable = executableFile()
            if (!runtimeVerified) throw IllegalStateException("Runtime não foi verificado pelo integrador")
            if (!executable.isFile || !executable.canExecute()) throw IllegalStateException("Executável ausente ou sem permissão de execução")
            val world = worldFile(config.worldName)
            if (!world.isFile) throw IllegalStateException("Arquivo de mundo ausente")
            val workingDirectory = runtimeDirectory.canonicalFile
            if (!workingDirectory.isDirectory) throw IllegalStateException("Diretório privado do runtime inválido")

            val command = mutableListOf(
                executable.absolutePath,
                "-world", world.absolutePath,
                "-port", config.port.toString(),
                "-players", config.maxPlayers.toString()
            )
            if (config.password.isNotEmpty()) {
                command += listOf("-password", config.password)
            }
            ProcessBuilder(command)
                .directory(workingDirectory)
                .redirectErrorStream(false)
                .start()
        } catch (e: Exception) {
            val reason = safeMessage(e)
            synchronized(lock) {
                currentStatus = ProcessEngineStatus.FAILED
                failureReason = reason
            }
            return EngineResult.Failed(reason)
        }

        synchronized(lock) {
            currentProcess = launch
            currentStatus = ProcessEngineStatus.RUNNING
            startedAt = System.currentTimeMillis()
        }
        startPipeReader(launch.inputStream, ProcessOutputStream.STDOUT)
        startPipeReader(launch.errorStream, ProcessOutputStream.STDERR)
        startExitWatcher(launch)
        return EngineResult.Success
    }

    /** Requests normal shutdown via stdin, then escalates to destroy/forcible destroy. */
    override fun stop(): EngineResult {
        val process = synchronized(lock) {
            val active = currentProcess
            if (active == null || !active.isAlive) {
                currentProcess = null
                currentStatus = ProcessEngineStatus.STOPPED
                return EngineResult.Success
            }
            currentStatus = ProcessEngineStatus.STOPPING
            active
        }

        try {
            runCatching {
                process.outputStream.bufferedWriter(Charset.forName("UTF-8")).apply {
                    write("exit")
                    newLine()
                    flush()
                }
            }
            if (!process.waitFor(stopGraceMillis, TimeUnit.MILLISECONDS)) {
                process.destroy()
                if (!process.waitFor(DESTROY_GRACE_MILLIS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(FORCE_WAIT_MILLIS, TimeUnit.MILLISECONDS)
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            process.destroyForcibly()
            synchronized(lock) {
                failureReason = "Interrompido durante parada segura"
                currentStatus = ProcessEngineStatus.FAILED
            }
            return EngineResult.Failed("Interrompido durante parada segura")
        } catch (e: Exception) {
            process.destroyForcibly()
            synchronized(lock) {
                failureReason = "Falha ao parar processo: ${safeMessage(e)}"
                currentStatus = ProcessEngineStatus.FAILED
            }
            return EngineResult.Failed(failureReason ?: "Falha ao parar processo")
        }

        if (process.isAlive) {
            synchronized(lock) {
                failureReason = "O processo não encerrou após encerramento forçado"
                currentStatus = ProcessEngineStatus.FAILED
            }
            return EngineResult.Failed(failureReason ?: "Falha ao parar processo")
        }
        synchronized(lock) {
            if (currentProcess === process) {
                currentProcess = null
                currentStatus = ProcessEngineStatus.STOPPED
            }
        }
        return EngineResult.Success
    }

    override fun close() {
        stop()
    }

    private fun validateConfig(config: ServerConfig) {
        require(config.worldName.matches(SAFE_WORLD_ID)) { "Nome/ID de mundo inválido" }
        require(config.port in 1..65535) { "Porta deve estar entre 1 e 65535" }
        require(config.maxPlayers in 1..255) { "Máximo de jogadores deve estar entre 1 e 255" }
        require(config.password.length <= MAX_PASSWORD_CHARS) { "Senha excede o limite permitido" }
        require(config.password.none { it == '\u0000' || it == '\n' || it == '\r' || it.isISOControl() }) {
            "Senha contém caracteres de controle não permitidos"
        }
    }

    private fun executableFile(): File {
        val root = runtimeDirectory.canonicalFile
        if (!root.isDirectory) throw IllegalStateException("Diretório privado do runtime inválido")
        val file = File(root, executableName).canonicalFile
        if (file.parentFile != root) throw SecurityException("Executável fora do diretório permitido")
        return file
    }

    private fun worldFile(worldId: String): File {
        val root = worldsDirectory.canonicalFile
        if (!root.isDirectory) throw IllegalStateException("Diretório de mundos inválido")
        val file = File(root, "$worldId.wld").canonicalFile
        if (file.parentFile != root) throw SecurityException("Arquivo de mundo fora do diretório permitido")
        return file
    }

    private fun startPipeReader(stream: java.io.InputStream, source: ProcessOutputStream) {
        Thread({
            try {
                BufferedReader(InputStreamReader(stream, Charset.forName("UTF-8"))).use { reader ->
                    while (true) {
                        val line = readBoundedLine(reader) ?: break
                        publishOutput(ProcessOutputLine(source, line))
                    }
                }
            } catch (e: Exception) {
                if (currentProcess?.isAlive == true) {
                    publishOutput(ProcessOutputLine(source, "[falha ao ler pipe: ${safeMessage(e)}]"))
                }
            }
        }, "terraria-${source.name.lowercase()}-reader").apply { isDaemon = true; start() }
    }

    /** Reads until newline while retaining at most maxOutputLineChars, even for hostile output. */
    private fun readBoundedLine(reader: BufferedReader): String? {
        val captured = StringBuilder(minOf(maxOutputLineChars, 256))
        var sawInput = false
        var truncated = false
        while (true) {
            val value = reader.read()
            if (value < 0) {
                if (!sawInput) return null
                break
            }
            sawInput = true
            val character = value.toChar()
            if (character == '\\n') break
            if (character == '\\r') continue
            if (captured.length < maxOutputLineChars) captured.append(character) else truncated = true
        }
        if (truncated) captured.append("…[truncado]")
        return captured.toString()
    }

    private fun publishOutput(line: ProcessOutputLine) {
        synchronized(lock) {
            if (history.size >= maxOutputLines) history.removeFirst()
            history.addLast(line)
        }
        outputListeners.forEach { listener -> runCatching { listener(line) } }
    }

    private fun startExitWatcher(process: Process) {
        Thread({
            try {
                val code = process.waitFor()
                synchronized(lock) {
                    if (currentProcess === process) {
                        exitCode = code
                        val wasRequestedStop = currentStatus == ProcessEngineStatus.STOPPING
                        currentProcess = null
                        currentStatus = if (wasRequestedStop || code == 0) ProcessEngineStatus.STOPPED else ProcessEngineStatus.CRASHED
                        if (!wasRequestedStop && code != 0) failureReason = "Processo encerrou inesperadamente (código $code)"
                    }
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }, "terraria-process-watcher").apply { isDaemon = true; start() }
    }

    private fun safeMessage(error: Exception): String =
        (error.message ?: error.javaClass.simpleName).replace(Regex("[\\r\\n\\u0000]"), " ").take(240)

    private companion object {
        val SAFE_FILE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        val SAFE_WORLD_ID = Regex("[A-Za-z0-9_-]{1,64}")
        const val MAX_PASSWORD_CHARS = 64
        const val MAX_STDIN_CHARS = 1024
        const val DEFAULT_STOP_GRACE_MILLIS = 5_000L
        const val MAX_STOP_GRACE_MILLIS = 10_000L
        const val DESTROY_GRACE_MILLIS = 1_000L
        const val FORCE_WAIT_MILLIS = 1_000L
        const val DEFAULT_MAX_OUTPUT_LINES = 500
        const val MAX_OUTPUT_LINES_LIMIT = 5_000
        const val DEFAULT_MAX_OUTPUT_LINE_CHARS = 4_096
        const val MAX_OUTPUT_LINE_CHARS_LIMIT = 16_384
    }
}
