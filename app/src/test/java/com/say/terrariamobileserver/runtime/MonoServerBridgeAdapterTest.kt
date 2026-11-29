package com.say.terrariamobileserver.runtime

import com.say.terrariamobileserver.service.ConsoleEntry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/** Contract tests that do not load the experimental native library. */
internal object MonoServerBridgeAdapterTest {
    fun runAll() {
        genericInteractiveContractFailsClosed()
        confirmedRunUsesDisposableCopyOnDedicatedThreadAndForwardsRealReport()
    }

    private fun genericInteractiveContractFailsClosed() = withFixture { root, world, paths ->
        var invoked = false
        val adapter = MonoServerBridgeAdapter(File(root, "workspace"), paths) {
            invoked = true
            "unexpected"
        }
        check(adapter.probe() == null)
        check(adapter.start("unused", 7777, 8, "", noCallbacks()) != 0)
        check(adapter.stop() != 0)
        check(adapter.sendCommand("help") != 0)
        val unconfirmed = runCatching {
            adapter.runDisposableExperiment(world, 7777, 8, "", false, noCallbacks())
        }
        check(unconfirmed.isFailure)
        check(!invoked)
    }

    private fun confirmedRunUsesDisposableCopyOnDedicatedThreadAndForwardsRealReport() = withFixture { root, source, paths ->
        val original = source.readBytes()
        val workspace = File(root, "workspace")
        var invocation: MonoHostInvocation? = null
        var invokedOn: Thread? = null
        val report = "Terraria managed entry point returned. Exit code: 7. Runtime remains initialized; restart app before another run."
        val adapter = MonoServerBridgeAdapter(workspace, paths) { call ->
            invocation = call
            invokedOn = Thread.currentThread()
            val serverConfig = File(call.serverArguments[1])
            val configText = serverConfig.readText()
            check(configText.contains("world=${serverConfig.parentFile.resolve("world.wld").canonicalPath}"))
            check(configText.contains("port=7777"))
            check(configText.contains("maxplayers=8"))
            check(configText.contains("password=test-secret"))
            report
        }
        val output = mutableListOf<ConsoleEntry>()
        val exits = mutableListOf<Pair<Int, String?>>()
        val callbacks = object : NativeEngineBridge.Callbacks {
            override fun onOutput(stream: String, text: String) {
                output += ConsoleEntry(stream, text, System.currentTimeMillis())
            }
            override fun onExit(exitCode: Int, reason: String?) { exits += exitCode to reason }
        }
        val caller = Thread.currentThread()
        val handle = adapter.runDisposableExperiment(source, 7777, 8, "test-secret", true, callbacks)
        val outcome = handle.await(10, TimeUnit.SECONDS)
        check(outcome == MonoServerRunOutcome.ManagedExit(7, report))
        check(handle.thread.name.startsWith("terraria-mono-experiment-"))
        check(invokedOn != null && invokedOn !== caller && invokedOn === handle.thread)
        check(invocation?.explicitlyConfirmed == true)
        check(invocation?.serverArguments?.contentEquals(arrayOf("-config", invocation!!.serverArguments[1])) == true)
        check(invocation!!.serverArguments[1].startsWith(workspace.canonicalPath + File.separator))
        check(!invocation!!.serverArguments[1].contains(source.canonicalPath))
        check(output.single().stream == "DIAGNOSTIC" && output.single().text == report)
        check(exits.single() == (7 to report))
        check(source.readBytes().contentEquals(original))
        check(workspace.listFiles().orEmpty().isEmpty())
    }

    private inline fun withFixture(block: (File, File, MonoHostPaths) -> Unit) {
        val root = createTempDir(prefix = "mono-bridge-test-")
        try {
            val server = File(root, "server").apply { check(mkdirs()) }
            val runtime = File(root, "runtime").apply { check(mkdirs()) }
            val monoConfig = File(root, "mono-config").apply { check(mkdirs()) }
            val worlds = File(root, "worlds").apply { check(mkdirs()) }
            val assembly = File(server, "TerrariaServer.exe").apply { writeBytes(byteArrayOf(1)) }
            val source = File(worlds, "source.wld").apply { writeBytes(validWorldHeader()) }
            block(root, source, MonoHostPaths(assembly, server, runtime, monoConfig))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun noCallbacks() = object : NativeEngineBridge.Callbacks {
        override fun onOutput(stream: String, text: String) = error("No output expected")
        override fun onExit(exitCode: Int, reason: String?) = error("No exit expected")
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

    private fun ByteArrayOutputStream.writeLeShort(value: Int) { write(value and 255); write(value ushr 8 and 255) }
    private fun ByteArrayOutputStream.writeLeInt(value: Int) {
        write(value and 255); write(value ushr 8 and 255); write(value ushr 16 and 255); write(value ushr 24 and 255)
    }
    private fun ByteArrayOutputStream.writeLeLong(value: Long) { writeLeInt(value.toInt()); writeLeInt((value ushr 32).toInt()) }
}

fun main() = MonoServerBridgeAdapterTest.runAll()
