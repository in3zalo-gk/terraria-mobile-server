package com.say.terrariamobileserver.runtime

import com.say.terrariamobileserver.service.ConsoleEntry
import java.io.ByteArrayOutputStream
import java.io.File

/** Dependency-free tests matching the existing app test style; invoke runAll() for execution. */
internal object NativeServerEngineTest {
    fun runAll() {
        engineFailsClosedUnlessIntegratorAndHandshakeVerify()
        startUsesOnlyConfinedWorldAndPreservesRealLogs()
        rejectsUnsafeWorldAndCommands()
        reportsAsynchronousNativeExit()
    }

    private fun engineFailsClosedUnlessIntegratorAndHandshakeVerify() = withFixture { _, worlds, bridge ->
        val good = NativeServerEngine(worlds, bridge, integratorVerified = true)
        check(good.isAvailable)
        check(!NativeServerEngine(worlds, bridge, integratorVerified = false).isAvailable)
        bridge.info = bridge.info.copy(apiVersion = 99)
        check(!good.isAvailable)
        bridge.info = bridge.info.copy(apiVersion = NativeServerEngine.JNI_API_VERSION, abi = "x86_64")
        check(!good.isAvailable)
    }

    private fun startUsesOnlyConfinedWorldAndPreservesRealLogs() = withFixture { _, worlds, bridge ->
        val engine = NativeServerEngine(worlds, bridge, integratorVerified = true)
        val seen = mutableListOf<ConsoleEntry>()
        engine.addConsoleListener(seen::add)
        check(engine.start(ServerConfig("world_1", 7777, 8, "")) == EngineResult.Success)
        check(bridge.startedWorld == File(worlds, "world_1.wld").canonicalPath)
        bridge.callbacks!!.onOutput("STDOUT", "native server ready")
        check(seen.single().text == "native server ready")
        check(engine.sendConsoleCommand("help") == EngineResult.Success)
        check(engine.stop() == EngineResult.Success)
        check(bridge.stopped)
    }

    private fun rejectsUnsafeWorldAndCommands() = withFixture { _, worlds, bridge ->
        val engine = NativeServerEngine(worlds, bridge, integratorVerified = true)
        check(engine.start(ServerConfig("../escape", 7777, 8, "")) is EngineResult.Failed)
        check(bridge.startedWorld == null)
        check(engine.sendConsoleCommand("exit\nmalicious") is EngineResult.Failed)
        check(!bridge.stopped)
    }

    private fun reportsAsynchronousNativeExit() = withFixture { _, worlds, bridge ->
        val engine = NativeServerEngine(worlds, bridge, integratorVerified = true)
        val events = mutableListOf<EngineLifecycleEvent>()
        engine.addLifecycleListener(events::add)
        check(engine.start(ServerConfig("world_1", 7777, 8, "")) == EngineResult.Success)
        bridge.callbacks!!.onExit(9, "native crash")
        check(events.any { it.status == EngineLifecycleStatus.CRASHED && it.reason == "native crash" })
        check(engine.sendConsoleCommand("help") is EngineResult.Failed)
    }

    private inline fun withFixture(block: (File, File, FakeBridge) -> Unit) {
        val root = createTempDir(prefix = "native-engine-test-")
        try {
            val worlds = File(root, "worlds/data").apply { check(mkdirs()) }
            File(worlds, "world_1.wld").writeBytes(validWorldHeader())
            block(root, worlds, FakeBridge())
        } finally { root.deleteRecursively() }
    }

    private fun validWorldHeader(): ByteArray {
        val out = ByteArrayOutputStream()
        out.writeLeInt(279); out.write("relogic".toByteArray(Charsets.US_ASCII)); out.write(2)
        out.writeLeInt(0); out.writeLeLong(0); out.writeLeShort(2)
        out.writeLeInt(36); out.writeLeInt(90); out.writeLeShort(0)
        out.write(0); out.write(0); out.writeLeLong(0); repeat(16) { out.write(0) }
        repeat(5) { out.writeLeInt(0) }; out.writeLeInt(4200); out.writeLeInt(1200); out.write(9)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeLeShort(v: Int) { write(v and 255); write(v ushr 8 and 255) }
    private fun ByteArrayOutputStream.writeLeInt(v: Int) {
        write(v and 255); write(v ushr 8 and 255); write(v ushr 16 and 255); write(v ushr 24 and 255)
    }
    private fun ByteArrayOutputStream.writeLeLong(v: Long) { writeLeInt(v.toInt()); writeLeInt((v ushr 32).toInt()) }

    private class FakeBridge : NativeEngineBridge {
        var info = NativeEngineInfo(NativeServerEngine.JNI_API_VERSION, "arm64-v8a", "test", true)
        var startedWorld: String? = null
        var callbacks: NativeEngineBridge.Callbacks? = null
        var stopped = false
        override fun probe() = info
        override fun start(worldPath: String, port: Int, maxPlayers: Int, password: String, callbacks: NativeEngineBridge.Callbacks): Int {
            startedWorld = worldPath; this.callbacks = callbacks; return 0
        }
        override fun stop(): Int { stopped = true; return 0 }
        override fun sendCommand(command: String) = 0
    }
}

fun main() = NativeServerEngineTest.runAll()
