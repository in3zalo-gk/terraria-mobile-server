package com.say.terrariamobileserver.worlds

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Structural checks for the Terraria world header; this is not a full world parser. */
internal object WorldFileRules {
    const val MAX_WORLD_BYTES: Long = 512L * 1024L * 1024L
    private const val MIN_SUPPORTED_VERSION = 135
    /** Terraria 1.4.6.1 uses world-file version 329. */
    private const val MAX_SUPPORTED_VERSION = 329
    private const val MAX_SECTION_COUNT = 64
    private const val MAX_STRING_BYTES = 1 shl 20
    private const val MAX_WORLD_DIMENSION = 100_000
    private const val MAX_WORLD_TILES = 100_000_000L
    private val idPattern = Regex("[A-Za-z0-9_-]{1,64}")
    private val fileMagic = "relogic".toByteArray(Charsets.US_ASCII)

    fun requireWorldId(id: String) {
        require(idPattern.matches(id)) { "ID de mundo inválido" }
    }

    /**
     * Checks the versioned Terraria metadata header, section table and the start of
     * section 0. This rejects short/truncated headers and out-of-file section offsets,
     * but intentionally does not claim to validate every compressed/tile payload.
     */
    @Throws(IOException::class)
    fun validateWorldFile(file: File): Long {
        if (!file.isFile) throw IOException("Arquivo de mundo ausente ou inválido")
        RandomAccessFile(file, "r").use { input ->
            val size = input.length()
            if (size < 4L || size > MAX_WORLD_BYTES) {
                throw IOException("Tamanho de mundo inválido: $size bytes")
            }

            val version = input.readIntLE()
            if (version !in MIN_SUPPORTED_VERSION..MAX_SUPPORTED_VERSION) {
                throw IOException("Versão de mundo não suportada: $version")
            }

            // FileMetadata in Terraria 1.3.5+ is the raw 7-byte "relogic" marker,
            // file type byte, revision uint32, and flags uint64.
            val magic = ByteArray(fileMagic.size)
            input.readFully(magic)
            if (!magic.contentEquals(fileMagic)) throw IOException("Assinatura de arquivo Terraria inválida")
            input.readUnsignedByte() // File type is intentionally not restricted here.
            input.readIntLE()        // Revision
            input.readLongLE()       // Metadata flags

            val sectionCount = input.readShortLE().toInt()
            if (sectionCount !in 2..MAX_SECTION_COUNT) {
                throw IOException("Quantidade de seções inválida: $sectionCount")
            }
            // The official 1.4.6.1 (version 329) world has eleven sections.
            if (version == MAX_SUPPORTED_VERSION && sectionCount != 11) {
                throw IOException("Quantidade de seções incompatível com o mundo 1.4.6.1")
            }
            val pointers = IntArray(sectionCount)
            for (i in pointers.indices) pointers[i] = input.readIntLE()

            val tileTypeCount = input.readUnsignedShortLE()
            val packedFrameFlagsBytes = (tileTypeCount + 7L) / 8L
            requireAvailable(input, packedFrameFlagsBytes, size, "Flags de tiles truncadas")
            input.seek(input.filePointer + packedFrameFlagsBytes)

            val sectionZeroStart = input.filePointer
            if (pointers[0].toLong() != sectionZeroStart) {
                throw IOException("Início da seção de cabeçalho inconsistente")
            }
            var previous = sectionZeroStart - 1
            for ((index, pointer) in pointers.withIndex()) {
                val offset = pointer.toLong()
                if (offset <= previous || offset >= size) {
                    throw IOException("Ponteiro de seção inválido: índice $index, offset $pointer")
                }
                previous = offset
            }

            // Read only the stable beginning of the 1.4.x world header. Length-prefixed
            // strings use .NET's 7-bit encoded byte length; bound them before seeking.
            val firstSectionEnd = pointers[1].toLong()
            skipTerrariaString(input, firstSectionEnd, size) // world name
            if (version >= 179) {
                if (version == 179) input.readIntLE() else skipTerrariaString(input, firstSectionEnd, size) // seed
                requireAvailable(input, 8L, firstSectionEnd, "WorldGeneratorVersion truncado")
                input.readLongLE()
            }
            if (version >= 181) {
                requireAvailable(input, 16L, firstSectionEnd, "Identificador único truncado")
                input.seek(input.filePointer + 16L)
            }
            // world id, bounds, and dimensions are all signed little-endian int32 values.
            requireAvailable(input, 28L, firstSectionEnd, "Cabeçalho do mundo truncado")
            repeat(5) { input.readIntLE() } // world id + four world bounds
            val width = input.readIntLE()
            val height = input.readIntLE()
            if (width !in 1..MAX_WORLD_DIMENSION || height !in 1..MAX_WORLD_DIMENSION ||
                width.toLong() * height.toLong() > MAX_WORLD_TILES
            ) {
                throw IOException("Dimensões de mundo inválidas: ${width}x$height")
            }
            return size
        }
    }

    private fun skipTerrariaString(input: RandomAccessFile, sectionEnd: Long, fileSize: Long) {
        var length = 0
        var shift = 0
        var terminated = false
        while (shift <= 28) {
            requireAvailable(input, 1L, minOf(sectionEnd, fileSize), "String do cabeçalho truncada")
            val value = input.readUnsignedByte()
            if (shift == 28 && (value and 0xF0) != 0) throw IOException("Comprimento de string inválido")
            length = length or ((value and 0x7F) shl shift)
            if ((value and 0x80) == 0) {
                terminated = true
                break
            }
            shift += 7
        }
        if (!terminated || length < 0 || length > MAX_STRING_BYTES) {
            throw IOException("Comprimento de string inválido")
        }
        requireAvailable(input, length.toLong(), minOf(sectionEnd, fileSize), "String do cabeçalho truncada")
        input.seek(input.filePointer + length.toLong())
    }

    private fun requireAvailable(input: RandomAccessFile, count: Long, boundary: Long, message: String) {
        if (count < 0L || input.filePointer > boundary || count > boundary - input.filePointer) {
            throw IOException(message)
        }
    }

    private fun RandomAccessFile.readIntLE(): Int =
        readUnsignedByte() or (readUnsignedByte() shl 8) or
            (readUnsignedByte() shl 16) or (readUnsignedByte() shl 24)

    private fun RandomAccessFile.readShortLE(): Short =
        (readUnsignedByte() or (readUnsignedByte() shl 8)).toShort()

    private fun RandomAccessFile.readUnsignedShortLE(): Int =
        readUnsignedByte() or (readUnsignedByte() shl 8)

    private fun RandomAccessFile.readLongLE(): Long =
        (readIntLE().toLong() and 0xFFFF_FFFFL) or (readIntLE().toLong() shl 32)
}
