package com.say.terrariamobileserver.runtime

/** Contract for a separately supplied, verified server runtime. No engine is bundled. */
interface ServerEngine {
    val isAvailable: Boolean
    fun start(config: ServerConfig): EngineResult
    fun stop(): EngineResult
}

data class ServerConfig(
    val worldName: String,
    val port: Int,
    val maxPlayers: Int,
    val password: String
)

sealed interface EngineResult {
    data object Success : EngineResult
    data class Unavailable(val reason: String) : EngineResult
    data class Failed(val reason: String) : EngineResult
}

/** Fail-closed placeholder: UI must not report a running server without a real engine. */
object UnconfiguredServerEngine : ServerEngine {
    override val isAvailable: Boolean = false
    override fun start(config: ServerConfig) = EngineResult.Unavailable("Nenhum runtime configurado")
    override fun stop() = EngineResult.Unavailable("Nenhum runtime configurado")
}
