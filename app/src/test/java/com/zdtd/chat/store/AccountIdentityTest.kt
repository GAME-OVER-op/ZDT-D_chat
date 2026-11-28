package com.zdtd.chat.store

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import com.example.engine.YggCryptoEngine
import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.crypto.Ed25519
import com.zdtd.chat.store.AccountIdentity.SaveResult
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AccountIdentityTest {
    @get:Rule val temporary = TemporaryFolder()

    private val valid = List(11) { "abandon" } + "about"
    private val alternative = List(11) { "zoo" } + "wrong"

    @Test
    fun freshInstallRestoresSameSigningKeyCryptoIdAndYggIdentity() {
        val oldContext = installation()
        val newContext = installation()
        assertEquals(SaveResult.SAVED, AccountIdentity(oldContext).create())
        val old = AccountIdentity(oldContext).loadOrCreateMnemonic()
        assertFalse(AccountIdentity(newContext).exists())

        val enteredText = "\n \t" + old.joinToString("  \u00a0") { it.uppercase() } + "\n"
        assertEquals(SaveResult.SAVED, AccountIdentity(newContext).restore(enteredText))
        assertTrue(AccountIdentity(newContext).exists())
        val restored = AccountIdentity(newContext).loadOrCreateMnemonic()

        assertEquals(old, restored)
        val oldKey = publicKey(old)
        val restoredKey = publicKey(restored)
        assertEquals(oldKey, restoredKey)
        assertEquals(AutoConfig.cryptoIdFor(oldKey), AutoConfig.cryptoIdFor(restoredKey))
        assertEquals(
            YggCryptoEngine.deriveHierarchyFromMnemonic(old).yggNodePublicKeyHex,
            YggCryptoEngine.deriveHierarchyFromMnemonic(restored).yggNodePublicKeyHex,
        )
    }

    @Test
    fun rejectedPhraseDoesNotWriteAnIdentity() {
        val context = installation()
        val account = AccountIdentity(context)
        assertEquals(SaveResult.INVALID_PHRASE, account.restore(List(12) { "abandon" }.joinToString(" ")))
        assertNull(account.readMnemonic())
        assertTrue(context.filesDir.list().orEmpty().isEmpty())
    }

    @Test
    fun legacyFileKeepsItsOriginalParsingAndCannotBeReplaced() {
        val context = installation()
        val identityFile = file(context)
        val legacy = List(12) { "legacy$it" }
        val original = " ${legacy.joinToString("  ")}  ignored"
        identityFile.writeText(original)
        val account = AccountIdentity(context)

        assertTrue(account.exists())
        assertEquals(legacy, account.loadOrCreateMnemonic())
        assertEquals(SaveResult.ALREADY_EXISTS, account.restore(valid.joinToString(" ")))
        assertEquals(SaveResult.ALREADY_EXISTS, account.create())
        assertEquals(original, identityFile.readText())
    }

    @Test
    fun doesNotReplaceAnUnreadableIdentity() {
        val context = installation()
        val truncated = "old identity was truncated"
        file(context).writeText(truncated)
        val account = AccountIdentity(context)

        assertFalse(account.exists())
        assertThrows(IOException::class.java) { account.loadOrCreateMnemonic() }
        assertEquals(SaveResult.ALREADY_EXISTS, account.create())
        assertEquals(SaveResult.ALREADY_EXISTS, account.restore(valid.joinToString(" ")))
        assertEquals(truncated, file(context).readText())
    }

    @Test
    fun retriesAnInterruptedFirstWriteButProtectsALegacyAtomicBackup() {
        val context = installation()
        val interim = File(file(context).path + ".new").apply { writeText("incomplete first write") }
        assertNull(AccountIdentity(context).readMnemonic())
        assertEquals(SaveResult.SAVED, AccountIdentity(context).restore(valid.joinToString(" ")))
        assertFalse(interim.exists())

        val backupContext = installation()
        File(file(backupContext).path + ".bak").writeText(valid.joinToString(" "))
        val backedUp = AccountIdentity(backupContext)
        assertEquals(SaveResult.ALREADY_EXISTS, backedUp.restore(alternative.joinToString(" ")))
        assertEquals(valid, backedUp.readMnemonic())
    }

    @Test
    fun concurrentImportsOnlyCommitOneIdentity() {
        val context = installation()
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val imports = listOf(valid, alternative).associateWith { words ->
                executor.submit(Callable {
                    check(start.await(5, TimeUnit.SECONDS))
                    AccountIdentity(context).restore(words.joinToString(" "))
                })
            }
            start.countDown()
            val results = imports.mapValues { (_, future) -> future.get(5, TimeUnit.SECONDS) }
            assertEquals(setOf(SaveResult.SAVED, SaveResult.ALREADY_EXISTS), results.values.toSet())
            val winner = results.entries.single { (_, result) -> result == SaveResult.SAVED }.key
            assertEquals(winner, AccountIdentity(context).readMnemonic())
        } finally {
            executor.shutdownNow()
        }
    }

    private fun installation(): Context {
        val dir = temporary.newFolder()
        return object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir() = dir
        }
    }

    private fun file(context: Context) = File(context.filesDir, "zdtd_identity.txt")

    private fun publicKey(words: List<String>): String {
        val seed = YggCryptoEngine.sha256Bytes(("zdtd-sign:v1:" + words.joinToString(" ")).toByteArray(Charsets.UTF_8))
        return Ed25519.publicKeyFromSeed(seed).joinToString("") { "%02x".format(it) }
    }
}
