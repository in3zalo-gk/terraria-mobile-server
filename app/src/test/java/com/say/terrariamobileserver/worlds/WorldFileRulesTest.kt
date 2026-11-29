package com.say.terrariamobileserver.worlds

import java.io.File
import java.io.IOException

/** Dependency-free checks; runAll() throws on the first failed assertion. */
internal object WorldFileRulesTest {
    fun runAll() {
        acceptsPlausibleLittleEndianWorldHeader()
        rejectsUnsafeWorldIds()
        rejectsEmptyAndInvalidHeaders()
        rejectsOversizedWorldFiles()
    }

    private fun acceptsPlausibleLittleEndianWorldHeader() = withTempFile { file ->
        file.writeBytes(plausibleWorldHeader())
        check(WorldFileRules.validateWorldFile(file) == file.length())
    }

    private fun plausibleWorldHeader(): ByteArray {
        // A minimal version-279 metadata block and two ordered section pointers.
        val sectionZeroStart = 36
        val sectionEnd = 90
        val output = java.io.ByteArrayOutputStream()
        output.writeLittleEndianInt(279)
        output.write("relogic".toByteArray(Charsets.US_ASCII))
        output.write(2) // file type
        output.writeLittleEndianInt(0) // revision
        output.writeLittleEndianLong(0L) // metadata flags
        output.writeLittleEndianShort(2) // section count
        output.writeLittleEndianInt(sectionZeroStart)
        output.writeLittleEndianInt(sectionEnd)
        output.writeLittleEndianShort(0) // tile type count
        check(output.size() == sectionZeroStart)

        output.write(0) // empty world name
        output.write(0) // empty seed
        output.writeLittleEndianLong(0L) // world generator version
        repeat(16) { output.write(0) } // world UUID
        repeat(5) { output.writeLittleEndianInt(0) } // world id and bounds
        output.writeLittleEndianInt(4200) // width
        output.writeLittleEndianInt(1200) // height
        check(output.size() == sectionEnd)
        output.write(9) // opaque payload byte beyond the checked header
        return output.toByteArray()
    }

    private fun java.io.ByteArrayOutputStream.writeLittleEndianShort(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun java.io.ByteArrayOutputStream.writeLittleEndianInt(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }

    private fun java.io.ByteArrayOutputStream.writeLittleEndianLong(value: Long) {
        writeLittleEndianInt(value.toInt())
        writeLittleEndianInt((value ushr 32).toInt())
    }

    private fun rejectsUnsafeWorldIds() {
        listOf("../outside", "a/b", "a\\b", "", ".", "..", "x".repeat(65)).forEach { id ->
            check(runCatching { WorldFileRules.requireWorldId(id) }.isFailure) { "Accepted unsafe id: $id" }
        }
        WorldFileRules.requireWorldId("My_world-01")
    }

    private fun rejectsEmptyAndInvalidHeaders() = withTempFile { file ->
        file.writeBytes(byteArrayOf())
        check(runCatching { WorldFileRules.validateWorldFile(file) }.exceptionOrNull() is IOException)
        file.writeBytes(byteArrayOf(0, 0, 0, 0))
        check(runCatching { WorldFileRules.validateWorldFile(file) }.exceptionOrNull() is IOException)
    }

    private fun rejectsOversizedWorldFiles() = withTempFile { file ->
        java.io.RandomAccessFile(file, "rw").use { it.setLength(WorldFileRules.MAX_WORLD_BYTES + 1) }
        check(runCatching { WorldFileRules.validateWorldFile(file) }.exceptionOrNull() is IOException)
    }

    private inline fun withTempFile(block: (File) -> Unit) {
        val file = File.createTempFile("world-rules-test-", ".wld")
        try { block(file) } finally { file.delete() }
    }
}

/** Allows running these dependency-free checks directly when no test framework is configured. */
fun main() = WorldFileRulesTest.runAll()
