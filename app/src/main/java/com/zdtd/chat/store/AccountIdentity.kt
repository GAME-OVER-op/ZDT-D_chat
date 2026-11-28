package com.zdtd.chat.store

import android.content.Context
import androidx.core.util.AtomicFile
import com.example.engine.YggCryptoEngine
import java.io.File
import java.io.IOException

/** Stores only the network identity, not the on-device profile, chat keys or history. */
class AccountIdentity(context: Context) {
    private val file = File(context.filesDir, "zdtd_identity.txt")
    private val legacyBackup = File(file.path + ".bak")
    private val atomic = AtomicFile(file)

    enum class SaveResult { SAVED, INVALID_PHRASE, ALREADY_EXISTS, STORAGE_ERROR }

    /** True only if the existing identity is usable. An unreadable file is still protected. */
    fun exists(): Boolean = try {
        readMnemonic() != null
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Returns null only for an empty installation; never regenerates over a damaged file. */
    fun readMnemonic(): List<String>? = synchronized(lock) { readLocked() }

    /** For VM startup after onboarding (and pre-onboarding callers in tests). */
    fun loadOrCreateMnemonic(): List<String> = synchronized(lock) {
        readLocked() ?: YggCryptoEngine.generateFreshMnemonic12().also(::writeLocked)
    }

    fun create(): SaveResult = saveIfEmpty(YggCryptoEngine::generateFreshMnemonic12)

    fun restore(phrase: String): SaveResult {
        if (phrase.length > MAX_PHRASE_LENGTH) return SaveResult.INVALID_PHRASE
        val words = phrase.lowercase().split(whitespace).filter(String::isNotEmpty)
        if (!YggCryptoEngine.isValidMnemonic12(words)) return SaveResult.INVALID_PHRASE
        return saveIfEmpty { words }
    }

    private fun saveIfEmpty(words: () -> List<String>): SaveResult = synchronized(lock) {
        try {
            if (hasCommittedIdentity()) return@synchronized SaveResult.ALREADY_EXISTS
            writeLocked(words())
            SaveResult.SAVED
        } catch (_: IOException) {
            SaveResult.STORAGE_ERROR
        } catch (_: SecurityException) {
            SaveResult.STORAGE_ERROR
        }
    }

    // A .new without a base was never committed; AtomicFile can retry that initial write.
    private fun hasCommittedIdentity(): Boolean = file.exists() || legacyBackup.exists()

    private fun readLocked(): List<String>? {
        if (!hasCommittedIdentity()) return null
        return atomic.openRead().use { input ->
            val bytes = ByteArray(MAX_FILE_BYTES + 1)
            try {
                var size = 0
                while (size < bytes.size) {
                    val read = input.read(bytes, size, bytes.size - size)
                    if (read < 0) break
                    size += read
                }
                if (size > MAX_FILE_BYTES) throw IOException("Identity file is too large")
                // Match the old VM's parsing exactly. Validation applies only to new imports;
                // silently normalizing legacy words could change the signing key.
                val words = String(bytes, 0, size, Charsets.UTF_8).split(' ').filter { it.isNotBlank() }
                if (words.size < 12) throw IOException("Identity file is incomplete")
                words.take(12)
            } finally {
                bytes.fill(0)
            }
        }
    }

    private fun writeLocked(words: List<String>) {
        val bytes = words.joinToString(" ").toByteArray(Charsets.UTF_8)
        try {
            val output = atomic.startWrite()
            try {
                output.write(bytes)
                output.fd.sync() // AtomicFile itself may only log a sync error.
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
            atomic.finishWrite(output)
            if (readLocked() != words) throw IOException("Identity file was not committed")
        } finally {
            bytes.fill(0)
        }
    }

    private companion object {
        // All identity consumers run in the default app process. AtomicFile needs caller locking.
        val lock = Any()
        val whitespace = Regex("[\\s\\p{Z}]+")
        const val MAX_PHRASE_LENGTH = 256
        const val MAX_FILE_BYTES = 4096
    }
}
