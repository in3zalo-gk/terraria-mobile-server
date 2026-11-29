package com.say.terrariamobileserver.runtime

import com.say.terrariamobileserver.worlds.WorldFileRules
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Paths for the experimental Mono host; these are supplied by the integrator, not guessed. */
data class MonoHostPaths(
    val serverAssembly: File,
    val serverWorkingDirectory: File,
    val monoAssembliesDirectory: File,
    val monoConfigDirectory: File
)

/** Exact argument bundle sent to MonoServerBridge.runServer(). */
data class MonoHostInvocation(
    val serverAssembly: String,
    val serverWorkingDirectory: String,
    val monoAssembliesDirectory: String,
    val monoConfigDirectory: String,
    val serverArguments: Array<String>,
    val explicitlyConfirmed: Boolean
)

/** Injectable only to make the boundary testable; production resolves the Java JNI bridge lazily. */
fun interface MonoServerInvoker {
    fun run(invocation: MonoHostInvocation): String
}

sealed interface MonoServerRunOutcome {
    data class ManagedExit(val exitCode: Int, val diagnostic: String) : MonoServerRunOutcome
    data class BackendRefused(val diagnostic: String) : MonoServerRunOutcome
    data class Failed(val reason: String) : MonoServerRunOutcome
}

/** Completion handle for the blocking JNI call, which always runs on its own named thread. */
class MonoServerRunHandle internal constructor() {
    private val finished = CountDownLatch(1)
    @Volatile private var workerThread: Thread? = null
    @Volatile private var outcome: MonoServerRunOutcome? = null

    val thread: Thread get() = checkNotNull(workerThread) { "Run thread not attached" }

    internal fun attachThread(value: Thread) {
        check(workerThread == null)
        workerThread = value
    }

    fun await(timeout: Long, unit: TimeUnit = TimeUnit.MILLISECONDS): MonoServerRunOutcome? {
        if (!finished.await(timeout, unit)) return null
        return outcome
    }

    internal fun complete(value: MonoServerRunOutcome) {
        outcome = value
        finished.countDown()
    }
}

/**
 * Adapter for the experimental blocking Mono JNI host.
 *
 * The NativeEngineBridge surface cannot truthfully represent this backend: it has no probe,
 * stop, command channel, live output stream, or readiness callback. Accordingly probe() is
 * always null and the ordinary start/stop/command methods always reject. The separate explicit
 * experiment method makes one confirmed, disposable-world attempt on a dedicated thread; it
 * reports only the host's actual final diagnostic and an exit callback only when Mono reports
 * that the managed entry point really returned. It never reports RUNNING or fakes stdout.
 *
 * The caller must obtain explicit user confirmation before passing confirmedByUser=true. The
 * supplied source world is validated and copied into an ephemeral private workspace; the original
 * is never passed to Terraria and the copy is deleted after the blocking call returns.
 */
class MonoServerBridgeAdapter(
    private val workspaceRoot: File,
    private val paths: MonoHostPaths,
    private val invoker: MonoServerInvoker = ReflectiveMonoServerInvoker
) : NativeEngineBridge {
    override fun probe(): NativeEngineInfo? = null

    /** Not representable safely by NativeEngineBridge: a zero return would falsely mean RUNNING. */
    override fun start(
        worldPath: String,
        port: Int,
        maxPlayers: Int,
        password: String,
        callbacks: NativeEngineBridge.Callbacks
    ): Int = UNSUPPORTED

    /** The native host has no stop API and the runServer() call cannot be safely interrupted. */
    override fun stop(): Int = UNSUPPORTED

    /** The native host has no command channel. */
    override fun sendCommand(command: String): Int = UNSUPPORTED

    /**
     * Runs a strictly isolated experiment. This is deliberately not wired into the hosting
     * service because the backend cannot satisfy its interactive lifecycle contract.
     *
     * The result is delivered through the returned handle. Native diagnostics are forwarded as
     * a DIAGNOSTIC callback (not labelled stdout); onExit is emitted only for an actual managed
     * entry-point return code present in the native report.
     */
    fun runDisposableExperiment(
        sourceWorld: File,
        port: Int,
        maxPlayers: Int,
        password: String,
        confirmedByUser: Boolean,
        callbacks: NativeEngineBridge.Callbacks
    ): MonoServerRunHandle {
        require(confirmedByUser) { "A confirmação explícita do usuário é obrigatória" }
        require(port in 1..65535) { "Porta inválida" }
        require(maxPlayers in 1..255) { "Limite de jogadores inválido" }
        require(password.length <= 64 && password.none { it.isISOControl() }) { "Senha inválida" }
        val handle = MonoServerRunHandle()
        val thread = Thread({
            var isolatedWorkspace: File? = null
            var outcome: MonoServerRunOutcome = MonoServerRunOutcome.Failed("Execução interrompida")
            try {
                val invocation = prepareInvocation(sourceWorld, port, maxPlayers, password).also {
                    isolatedWorkspace = File(it.serverArguments[1]).parentFile
                }
                check(executionAttempted.compareAndSet(false, true)) {
                    "O host Mono permite no máximo uma tentativa por processo; reinicie o app antes de outra"
                }
                val report = invoker.run(invocation)
                safeCallback { callbacks.onOutput("DIAGNOSTIC", report) }
                val match = MANAGED_EXIT.find(report)
                val exitCode = match?.groupValues?.get(1)?.toIntOrNull()
                if (match != null && exitCode != null) {
                    safeCallback { callbacks.onExit(exitCode, report) }
                    outcome = MonoServerRunOutcome.ManagedExit(exitCode, report)
                } else {
                    outcome = MonoServerRunOutcome.BackendRefused(report)
                }
            } catch (failure: Exception) {
                outcome = MonoServerRunOutcome.Failed(safeMessage(failure))
            } catch (failure: LinkageError) {
                // Missing/incompatible JNI is an ordinary blocked experiment, not a fake callback.
                outcome = MonoServerRunOutcome.Failed(safeMessage(failure))
            } finally {
                val cleaned = isolatedWorkspace?.let { runCatching { it.deleteRecursively() }.getOrDefault(false) } ?: true
                if (!cleaned) outcome = MonoServerRunOutcome.Failed("A cópia isolada do mundo não pôde ser removida")
                handle.complete(outcome)
            }
        }, "terraria-mono-experiment-${runSequence.incrementAndGet()}")
        thread.isDaemon = true
        handle.attachThread(thread)
        thread.start()
        return handle
    }

    private fun prepareInvocation(sourceWorld: File, port: Int, maxPlayers: Int, password: String): MonoHostInvocation {
        val serverDir = requireDirectory(paths.serverWorkingDirectory, "Diretório do servidor")
        val assembly = paths.serverAssembly.canonicalFile
        require(assembly.isFile && assembly.name == "TerrariaServer.exe" && isChild(assembly, serverDir)) {
            "O assembly deve ser TerrariaServer.exe dentro do diretório do servidor"
        }
        val assemblies = requireDirectory(paths.monoAssembliesDirectory, "Perfil Mono")
        val configDir = requireDirectory(paths.monoConfigDirectory, "Configuração Mono")
        val world = sourceWorld.canonicalFile
        WorldFileRules.validateWorldFile(world)

        val root = workspaceRoot.canonicalFile
        if (!root.exists()) require(root.mkdirs()) { "Não foi possível criar a área privada de execução" }
        require(root.isDirectory) { "A área privada de execução não é um diretório" }
        val isolated = File(root, "mono-run-${UUID.randomUUID()}")
        require(isolated.mkdir()) { "Não foi possível criar área isolada para o mundo" }
        try {
            val copiedWorld = File(isolated, "world.wld")
            val before = sha256(world)
            FileInputStream(world).use { input -> FileOutputStream(copiedWorld).use { output -> input.copyTo(output) } }
            WorldFileRules.validateWorldFile(copiedWorld)
            require(before.contentEquals(sha256(world)) && before.contentEquals(sha256(copiedWorld))) {
                "O mundo mudou durante a cópia; execução recusada"
            }

            val serverConfig = File(isolated, "serverconfig.txt")
            val worldPath = copiedWorld.canonicalPath
            require(worldPath.none { it == '\n' || it == '\r' || it == '=' }) { "Caminho de mundo não representável no config" }
            val configText = buildString {
                append("world=").append(worldPath).append('\n')
                append("port=").append(port).append('\n')
                append("maxplayers=").append(maxPlayers).append('\n')
                if (password.isNotEmpty()) append("password=").append(password).append('\n')
            }
            serverConfig.writeText(configText, Charsets.UTF_8)
            return MonoHostInvocation(
                serverAssembly = assembly.path,
                serverWorkingDirectory = serverDir.path,
                monoAssembliesDirectory = assemblies.path,
                monoConfigDirectory = configDir.path,
                serverArguments = arrayOf("-config", serverConfig.canonicalPath),
                explicitlyConfirmed = true
            )
        } catch (failure: Exception) {
            isolated.deleteRecursively()
            throw failure
        }
    }

    private fun requireDirectory(file: File, description: String): File = file.canonicalFile.also {
        require(it.isDirectory) { "$description ausente ou inválido" }
    }

    private fun isChild(file: File, parent: File): Boolean =
        file.parentFile == parent || file.path.startsWith(parent.path + File.separator)

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    private fun safeCallback(block: () -> Unit) { runCatching(block) }
    private fun safeMessage(error: Throwable): String =
        (error.message ?: error.javaClass.simpleName).replace(Regex("[\\r\\n\\u0000]"), " ").take(240)

    companion object {
        /** Explicitly nonzero: NativeServerEngine must not infer a successful start. */
        const val UNSUPPORTED = -1000
        private val executionAttempted = AtomicBoolean(false)
        private val runSequence = java.util.concurrent.atomic.AtomicInteger(0)
        private val MANAGED_EXIT = Regex("Terraria managed entry point returned\\. Exit code: (-?\\d+)\\.")
    }
}

/** Reflection keeps app/ compilable without adding engine-android to Gradle or packaging it. */
private object ReflectiveMonoServerInvoker : MonoServerInvoker {
    override fun run(invocation: MonoHostInvocation): String {
        val bridge = Class.forName("com.say.terrariamobileserver.engine.MonoServerBridge")
        val method = bridge.getMethod(
            "runServer",
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Array<String>::class.java,
            Boolean::class.javaPrimitiveType!!
        )
        return try {
            method.invoke(
                null,
                invocation.serverAssembly,
                invocation.serverWorkingDirectory,
                invocation.monoAssembliesDirectory,
                invocation.monoConfigDirectory,
                invocation.serverArguments,
                invocation.explicitlyConfirmed
            ) as? String ?: throw IllegalStateException("MonoServerBridge retornou diagnóstico nulo")
        } catch (failure: java.lang.reflect.InvocationTargetException) {
            throw failure.targetException
        }
    }
}
