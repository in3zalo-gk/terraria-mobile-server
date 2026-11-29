package com.say.terrariamobileserver.worlds

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.atomic.AtomicLong

/**
 * Private, offline-only world storage. Construct with the real runtime state, e.g.
 * `WorldStorage(context) { serverEngineIsRunning }`. All world bytes remain in filesDir
 * unless a caller explicitly supplies a SAF document URI for import/export.
 */
class WorldStorage(
    context: Context,
    private val isServerRunning: () -> Boolean
) {
    private val resolver = context.applicationContext.contentResolver
    private val privateRoot = File(context.applicationContext.filesDir, "worlds").canonicalFile
    private val backupRoot = File(privateRoot, "backups").canonicalFile
    private val worldsRoot = File(privateRoot, "data").canonicalFile

    init {
        ensureDirectory(privateRoot, context.applicationContext.filesDir.canonicalFile)
        ensureDirectory(worldsRoot, privateRoot)
        ensureDirectory(backupRoot, privateRoot)
    }

    @Synchronized
    fun listWorlds(): List<WorldInfo> {
        ensureDirectory(worldsRoot, privateRoot)
        return worldsRoot.listFiles()
            .orEmpty()
            .filter { it.name.endsWith(WORLD_SUFFIX) && it.isFile && isDirectChild(it, worldsRoot) }
            .mapNotNull { file ->
                val id = file.name.removeSuffix(WORLD_SUFFIX)
                try { WorldFileRules.requireWorldId(id) } catch (_: IllegalArgumentException) { return@mapNotNull null }
                try {
                    WorldInfo(id, WorldFileRules.validateWorldFile(file), file.lastModified())
                } catch (_: IOException) {
                    null
                }
            }
            .sortedBy { it.id.lowercase() }
    }

    /** Imports a SAF-selected .wld byte stream to a private staging file, then atomically commits. */
    @Synchronized
    @Throws(IOException::class)
    fun importWorld(worldId: String, source: Uri): WorldInfo {
        requireOffline()
        WorldFileRules.requireWorldId(worldId)
        requireContentUri(source)
        val input = resolver.openInputStream(source) ?: throw IOException("Não foi possível abrir o documento selecionado")
        return input.use { stream -> importStream(worldId, stream) }
    }

    /** Exports the exact private .wld bytes to a SAF-created document URI. */
    @Synchronized
    @Throws(IOException::class)
    fun exportWorld(worldId: String, destination: Uri) {
        requireOffline()
        WorldFileRules.requireWorldId(worldId)
        requireContentUri(destination)
        val source = worldFile(worldId)
        WorldFileRules.validateWorldFile(source)
        val output = resolver.openOutputStream(destination, "wt")
            ?: throw IOException("Não foi possível abrir o documento de destino")
        output.use { stream -> FileInputStream(source).use { copyBounded(it, stream) } }
    }

    /** Creates a consistent private backup. Backups are deliberately allowed only while offline. */
    @Synchronized
    @Throws(IOException::class)
    fun createBackup(worldId: String): WorldBackup = synchronized(PROCESS_LOCK) {
        createBackupLocked(worldId)
    }

    @Throws(IOException::class)
    private fun createBackupLocked(worldId: String): WorldBackup {
        requireOffline()
        WorldFileRules.requireWorldId(worldId)
        val source = worldFile(worldId)
        val bytes = WorldFileRules.validateWorldFile(source)
        val sourceDigestBefore = sha256(source)
        val directory = backupDirectory(worldId)
        ensureDirectory(directory, backupRoot)
        val destination = nextBackupFile(directory)
        val staging = temporaryFile(directory, ".backup-")
        try {
            FileInputStream(source).use { input -> FileOutputStream(staging).use { output -> copyBounded(input, output) } }
            val copiedBytes = WorldFileRules.validateWorldFile(staging)
            val copiedDigest = sha256(staging)
            val sourceDigestAfter = sha256(source)
            if (copiedBytes != bytes || !sourceDigestBefore.contentEquals(copiedDigest) ||
                !sourceDigestBefore.contentEquals(sourceDigestAfter)
            ) throw IOException("O mundo mudou durante a criação do backup")
            requireOffline()
            atomicReplace(staging, destination)
            return WorldBackup(worldId, destination.name, bytes, destination.lastModified())
        } finally {
            staging.delete()
        }
    }

    @Synchronized
    fun listBackups(worldId: String): List<WorldBackup> {
        WorldFileRules.requireWorldId(worldId)
        val directory = backupDirectory(worldId)
        if (!directory.exists()) return emptyList()
        ensureDirectory(directory, backupRoot)
        return directory.listFiles().orEmpty()
            .filter { it.isFile && isDirectChild(it, directory) && BACKUP_NAME.matches(it.name) }
            .mapNotNull { file ->
                try {
                    val size = WorldFileRules.validateWorldFile(file)
                    WorldBackup(worldId, file.name, size, file.lastModified())
                } catch (_: IOException) { null }
            }
            .sortedByDescending { it.fileName }
    }

    /** Restores a listed private backup; the current version is backed up before replacement. */
    @Synchronized
    @Throws(IOException::class)
    fun restoreBackup(backup: WorldBackup): WorldInfo = synchronized(PROCESS_LOCK) {
        restoreBackupLocked(backup)
    }

    @Throws(IOException::class)
    private fun restoreBackupLocked(backup: WorldBackup): WorldInfo {
        requireOffline()
        WorldFileRules.requireWorldId(backup.worldId)
        require(BACKUP_NAME.matches(backup.fileName)) { "Referência de backup inválida" }
        val source = File(backupDirectory(backup.worldId), backup.fileName).canonicalFile
        if (!isDirectChild(source, backupDirectory(backup.worldId)) || !source.isFile) {
            throw IOException("Backup não encontrado")
        }
        val size = WorldFileRules.validateWorldFile(source)
        val sourceDigestBefore = sha256(source)
        val staging = temporaryFile(worldsRoot, ".restore-")
        try {
            FileInputStream(source).use { input -> FileOutputStream(staging).use { output -> copyBounded(input, output) } }
            val copiedSize = WorldFileRules.validateWorldFile(staging)
            val copiedDigest = sha256(staging)
            val sourceDigestAfter = sha256(source)
            if (copiedSize != size || !sourceDigestBefore.contentEquals(copiedDigest) ||
                !sourceDigestBefore.contentEquals(sourceDigestAfter)
            ) throw IOException("Backup alterado durante a restauração")
            val target = worldFile(backup.worldId)
            if (target.exists()) createBackup(backup.worldId)
            requireOffline()
            atomicReplace(staging, target)
            return WorldInfo(backup.worldId, copiedSize, target.lastModified())
        } finally {
            staging.delete()
        }
    }

    /** Caller must have shown and obtained explicit confirmation before passing true. */
    @Synchronized
    fun deleteWorld(worldId: String, confirmedByCaller: Boolean) = synchronized(PROCESS_LOCK) {
        deleteWorldLocked(worldId, confirmedByCaller)
    }

    private fun deleteWorldLocked(worldId: String, confirmedByCaller: Boolean) {
        if (!confirmedByCaller) throw SecurityException("Exclusão sem confirmação do chamador")
        requireOffline()
        WorldFileRules.requireWorldId(worldId)
        val target = worldFile(worldId)
        if (target.exists() && (!isDirectChild(target, worldsRoot) || !target.delete())) {
            throw IOException("Não foi possível excluir o mundo")
        }
        // Backups are intentionally retained; deleting them is a separate, explicit product decision.
    }

    private fun importStream(worldId: String, input: InputStream): WorldInfo = synchronized(PROCESS_LOCK) {
        importStreamLocked(worldId, input)
    }

    private fun importStreamLocked(worldId: String, input: InputStream): WorldInfo {
        val staging = temporaryFile(worldsRoot, ".import-")
        try {
            FileOutputStream(staging).use { output -> copyBounded(input, output) }
            val size = WorldFileRules.validateWorldFile(staging)
            val target = worldFile(worldId)
            if (target.exists()) {
                // Fail closed if the old file is already corrupt; never overwrite it blindly.
                createBackup(worldId)
            }
            requireOffline()
            atomicReplace(staging, target)
            return WorldInfo(worldId, size, target.lastModified())
        } finally {
            staging.delete()
        }
    }

    private fun worldFile(worldId: String): File {
        WorldFileRules.requireWorldId(worldId)
        val file = File(worldsRoot, "$worldId$WORLD_SUFFIX").canonicalFile
        if (!isDirectChild(file, worldsRoot)) throw SecurityException("Caminho de mundo inválido")
        return file
    }

    private fun backupDirectory(worldId: String): File {
        WorldFileRules.requireWorldId(worldId)
        val directory = File(backupRoot, worldId).canonicalFile
        if (!isDirectChild(directory, backupRoot)) throw SecurityException("Caminho de backup inválido")
        return directory
    }

    private fun requireOffline() {
        if (isServerRunning()) throw IllegalStateException("Desligue o servidor antes de alterar, importar, exportar ou fazer backup de mundos")
    }

    private fun requireContentUri(uri: Uri) {
        require(uri.scheme == "content") { "Use um documento escolhido pelo seletor SAF" }
    }

    private fun ensureDirectory(directory: File, expectedParent: File) {
        val canonical = directory.canonicalFile
        if (canonical.parentFile != expectedParent.canonicalFile) throw SecurityException("Diretório privado fora do local permitido")
        if (!canonical.exists() && !canonical.mkdirs()) throw IOException("Não foi possível criar diretório privado")
        if (!canonical.isDirectory || canonical.canonicalFile != canonical) throw IOException("Diretório privado inválido")
    }

    private fun isDirectChild(file: File, parent: File): Boolean = file.canonicalFile.parentFile == parent.canonicalFile

    private fun temporaryFile(directory: File, prefix: String): File {
        ensureDirectory(directory, directory.parentFile ?: throw IOException("Diretório temporário inválido"))
        return File.createTempFile(prefix, ".tmp", directory).canonicalFile.also {
            if (!isDirectChild(it, directory)) throw SecurityException("Arquivo temporário fora do diretório permitido")
        }
    }

    private fun nextBackupFile(directory: File): File {
        repeat(100) {
            val name = "backup-${System.currentTimeMillis()}-${backupCounter.incrementAndGet()}.wld"
            val candidate = File(directory, name).canonicalFile
            if (isDirectChild(candidate, directory) && !candidate.exists()) return candidate
        }
        throw IOException("Não foi possível reservar nome de backup")
    }

    private fun atomicReplace(staging: File, target: File) {
        if (!isDirectChild(staging, staging.parentFile!!) || !isDirectChild(target, target.parentFile!!)) {
            throw SecurityException("Tentativa de gravação fora do diretório privado")
        }
        try {
            Files.move(staging.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (e: Exception) {
            throw IOException("Commit atômico não disponível; arquivo original preservado", e)
        }
    }

    private fun copyBounded(input: InputStream, output: OutputStream): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) {
                // Some SAF providers legally make no progress on a bulk read. Fall back
                // to a single-byte read so a broken provider cannot spin forever.
                val one = input.read()
                if (one < 0) break
                total++
                if (total > WorldFileRules.MAX_WORLD_BYTES) throw IOException("Arquivo excede o limite de ${WorldFileRules.MAX_WORLD_BYTES} bytes")
                output.write(one)
                continue
            }
            total += count
            if (total > WorldFileRules.MAX_WORLD_BYTES) throw IOException("Arquivo excede o limite de ${WorldFileRules.MAX_WORLD_BYTES} bytes")
            output.write(buffer, 0, count)
        }
        output.flush()
        return total
    }

    private fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    data class WorldInfo(val id: String, val sizeBytes: Long, val modifiedAtMillis: Long)
    data class WorldBackup(val worldId: String, val fileName: String, val sizeBytes: Long, val createdAtMillis: Long)

    private companion object {
        val PROCESS_LOCK = Any()
        const val WORLD_SUFFIX = ".wld"
        val BACKUP_NAME = Regex("backup-[0-9]+-[0-9]+\\.wld")
        val backupCounter = AtomicLong()
    }
}
