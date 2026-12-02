package com.zdtd.chat.store

import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatReaction
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class ChatStoreTest {

    private lateinit var dir: File
    private lateinit var file: File

    @Before
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "chat-store-test-${System.nanoTime()}")
        dir.mkdirs()
        file = File(dir, "messages.txt")
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun saveAndLoadPreservesMessagesPeersAndCounters() {
        val store = ChatStore(file)
        assertTrue(store.addMessage(message("m1", 100L, "привет\nмир")))
        store.addPeer(ChatPeer("key-1", "cid-1", ChatRole.NODE, 5_000L, "LAN"))
        store.incrementSent()
        store.incrementReceived()
        store.close()

        assertTrue(file.isFile)
        val loaded = ChatStore(file)
        assertEquals(1, loaded.messages.value.size)
        assertEquals("m1", loaded.messages.value[0].id)
        assertEquals("привет\nмир", loaded.messages.value[0].text)
        assertEquals(1, loaded.peers.value.size)
        assertEquals(ChatRole.NODE, loaded.peers.value[0].role)
        assertEquals(5_000L, loaded.peers.value[0].lastSeenAtMs)
        assertEquals(1L, loaded.counters.value.sent)
        assertEquals(1L, loaded.counters.value.received)
        loaded.close()
    }

    @Test
    fun duplicateIdsAreRejectedAndMessagesAreOrderedByTimestamp() {
        val store = ChatStore(file)
        assertTrue(store.addMessage(message("second", 200L)))
        assertTrue(store.addMessage(message("first", 100L)))
        assertFalse(store.addMessage(message("second", 999L)))

        assertEquals(listOf("first", "second"), store.messages.value.map { it.id })
        assertEquals(100L, store.messages.value[0].timestampMs)
        assertEquals(200L, store.messages.value[1].timestampMs)
        assertEquals(2, store.messages.value.size)
        store.close()
    }

    @Test
    fun historyIsTrimmedToLimit() {
        val store = ChatStore(file)
        val total = AutoConfig.MESSAGE_HISTORY_LIMIT + 12
        repeat(total) { i ->
            assertTrue(store.addMessage(message("m$i", i.toLong())))
        }

        assertEquals(AutoConfig.MESSAGE_HISTORY_LIMIT, store.messages.value.size)
        assertFalse(store.messages.value.any { it.id == "m0" })
        assertTrue(store.messages.value.any { it.id == "m${total - 1}" })
        store.close()

        val loaded = ChatStore(file)
        assertEquals(AutoConfig.MESSAGE_HISTORY_LIMIT, loaded.messages.value.size)
        loaded.close()
    }

    @Test
    fun stalePeersLeaveOnlineButStayInHistory() {
        val store = ChatStore(file)
        val now = 10_000L
        store.addPeer(
            ChatPeer("old", "c1", ChatRole.PEER, now - AutoConfig.PEER_TIMEOUT_MS - 1L, "LAN")
        )
        store.addPeer(ChatPeer("fresh", "c2", ChatRole.NODE, now - 1_000L, "YGG"))

        store.markStalePeers(now)

        assertEquals(2, store.peers.value.size)
        assertEquals(listOf("fresh"), store.onlinePeers(now).map { it.publicKeyHex })
        store.close()
    }

    @Test
    fun brokenLinesAreSkippedOnLoad() {
        val store = ChatStore(file)
        assertTrue(store.addMessage(message("ok", 7L)))
        store.close()

        file.appendText("M|%%%not-base64%%%|a|a|PEER|a|1|0|SENT\n", Charsets.UTF_8)
        file.appendText("P|broken\n", Charsets.UTF_8)
        file.appendText("совершенно мусорная строка\n", Charsets.UTF_8)
        file.appendText("C|nan|1|2\n", Charsets.UTF_8)

        val loaded = ChatStore(file)
        assertEquals(1, loaded.messages.value.size)
        assertEquals("ok", loaded.messages.value[0].id)
        assertTrue(loaded.peers.value.isEmpty())
        loaded.close()
    }

    @Test
    fun clearMessagesKeepsPeersAndCounters() {
        val store = ChatStore(file)
        store.addMessage(message("m1", 1L))
        store.addPeer(ChatPeer("self", "cid", ChatRole.PEER, 1L, "LOCAL", isSelf = true))
        store.incrementSent()
        store.clearMessages()

        assertTrue(store.messages.value.isEmpty())
        assertEquals(1, store.peers.value.size)
        assertEquals(1L, store.counters.value.sent)
        assertTrue(store.onlinePeers(1L).any { it.isSelf })
        store.close()
    }

    @Test
    fun duplicateIdIsRejectedEvenAfterHistoryIsCleared() {
        val store = ChatStore(file)
        assertTrue(store.addMessage(message("replay-1", 100L)))
        store.clearMessages()

        val reopened = ChatStore(file)
        assertFalse(reopened.addMessage(message("replay-1", 100L)))
        assertTrue(reopened.messages.value.isEmpty())
        reopened.close()
        store.close()
    }

    @Test
    fun reactionsAreDeduplicatedAndPersisted() {
        val store = ChatStore(file)
        assertTrue(store.addMessage(message("m1", 1L)))
        val reaction = ChatReaction("👍", "author-key")

        assertTrue(store.addReaction("m1", reaction, false))
        assertFalse(store.addReaction("m1", reaction, false))
        assertEquals(listOf(reaction), store.messages.value.single().reactions)
        assertFalse(store.addReaction("missing", reaction, false))
        store.close()

        val reopened = ChatStore(file)
        assertEquals(listOf(reaction), reopened.findMessage("m1")?.reactions)
        assertTrue(reopened.addReaction("m1", reaction, true))
        assertFalse(reopened.addReaction("m1", reaction, true))
        assertTrue(reopened.findMessage("m1")?.reactions?.isEmpty() == true)
        reopened.close()
    }

    @Test
    fun attachmentProgressReactionsReplyAndWireSurviveRestart() {
        val store = ChatStore(file)
        val attachment = ChatAttachment(
            id = "tr-1",
            name = "файл.txt",
            mime = "text/plain",
            sizeBytes = 42L,
            chunksTotal = 4,
            chunksReceived = 2,
            localPath = "/tmp/файл.txt",
            kind = AttachmentKind.FILE
        )
        val message = message("m1", 100L).copy(
            attachment = attachment,
            reactions = listOf(ChatReaction("🙂", "key-1")),
            replyToId = "parent-1",
            wire = "ZDTC1\u001Ewire- frame"
        )
        assertTrue(store.addMessage(message))
        store.recordAttachment("tr-2", 3, 5, "/tmp/tr2")
        store.close()

        val reopened = ChatStore(file)
        val loaded = reopened.findMessage("m1")!!
        assertEquals(attachment, loaded.attachment)
        assertEquals(listOf(ChatReaction("🙂", "key-1")), loaded.reactions)
        assertEquals("parent-1", loaded.replyToId)
        assertEquals("ZDTC1\u001Ewire- frame", loaded.wire)
        assertEquals(attachment, reopened.attachments()["tr-1"])
        assertEquals(3, reopened.attachments()["tr-2"]?.chunksReceived)
        assertEquals(5, reopened.attachments()["tr-2"]?.chunksTotal)
        assertEquals("/tmp/tr2", reopened.attachments()["tr-2"]?.localPath)

        reopened.recordAttachment("tr-2", 5, 5, "/tmp/tr2-done")
        assertEquals(5, reopened.attachments()["tr-2"]?.chunksReceived)
        reopened.close()
    }

    @Test
    fun framesForHistoryAreOrderedByTimeAndLimited() {
        val store = ChatStore(file)
        assertTrue(store.addMessage(message("late", 300L).copy(wire = "wire-late")))
        assertTrue(store.addMessage(message("no-wire", 250L)))
        assertTrue(store.addMessage(message("early", 200L).copy(wire = "wire-early")))
        assertTrue(store.addMessage(message("middle", 100L).copy(wire = "wire-middle")))

        assertEquals(
            listOf("wire-middle", "wire-early", "wire-late"),
            store.framesForHistory(0L, 10)
        )
        assertEquals(listOf("wire-early", "wire-late"), store.framesForHistory(200L, 10))
        assertEquals(listOf("wire-middle", "wire-early"), store.framesForHistory(0L, 2))
        assertTrue(store.framesForHistory(0L, 0).isEmpty())
        assertTrue(store.framesForHistory(0L, -1).isEmpty())
        assertEquals("wire-late", store.findMessage("late")?.wire)
        assertNull(store.findMessage("unknown"))
        store.close()
    }

    @Test
    fun legacyMAndALinesLoadWithEmptyNewFields() {
        file.writeText(
            listOf(
                listOf(
                    "M", b64("legacy"), b64("aa"), b64("bb"), "PEER", b64("старое"),
                    "7", "0", b64("RECEIVED")
                ).joinToString("|"),
                listOf("A", b64("old-transfer"), "2", b64("/tmp/old")).joinToString("|"),
                listOf(
                    "P", b64("self-key"), b64("cid"), "PEER", "5", b64("LOCAL"), "1"
                ).joinToString("|"),
                "C|0|0|1"
            ).joinToString("\n") + "\n",
            Charsets.UTF_8
        )

        val store = ChatStore(file)
        val loaded = store.findMessage("legacy")!!
        assertEquals("старое", loaded.text)
        assertNull(loaded.attachment)
        assertTrue(loaded.reactions.isEmpty())
        assertEquals("", loaded.replyToId)
        assertEquals("", loaded.wire)
        assertEquals("general", loaded.conversationId)
        assertEquals(2, store.attachments()["old-transfer"]?.chunksReceived)
        assertEquals(0, store.attachments()["old-transfer"]?.chunksTotal)
        assertTrue(store.framesForHistory(0L, 10).isEmpty())

        val self = store.peers.value.single { it.isSelf }
        assertEquals("", self.displayName)
        assertEquals(0L, self.profileVersion)
        store.close()
    }

    @Test
    fun profileIsSavedAndRestoredOnSelfPeer() {
        val store = ChatStore(file)
        store.addPeer(
            ChatPeer(
                publicKeyHex = "self", cryptoId = "cid", role = ChatRole.PEER,
                lastSeenAtMs = 1L, transport = "LOCAL", isSelf = true,
                displayName = "Ник", statusText = "в сети", avatarBase64 = "avatar", profileVersion = 7L
            )
        )
        store.close()

        val reopened = ChatStore(file)
        val profile = reopened.peers.value.single { it.isSelf }
        assertEquals("Ник", profile.displayName)
        assertEquals("в сети", profile.statusText)
        assertEquals("avatar", profile.avatarBase64)
        assertEquals(7L, profile.profileVersion)
        // ViewModel создаёт локального пира заново без полей профиля — они не должны теряться.
        reopened.addPeer(ChatPeer("self", "cid", ChatRole.PEER, 2L, "LOCAL", isSelf = true))
        assertEquals("Ник", reopened.peers.value.single { it.displayName == "Ник" }.displayName)
        reopened.close()

        val third = ChatStore(file)
        assertEquals("Ник", third.peers.value.single { it.isSelf }.displayName)
        assertEquals(7L, third.peers.value.single { it.isSelf }.profileVersion)
        third.close()
    }

    @Test
    fun conversationIdIsPersisted() {
        val store = ChatStore(file)
        assertTrue(store.addMessage(message("private-1", 5L).copy(conversationId = "aabbcc")))
        assertTrue(store.addMessage(message("general-1", 6L)))
        store.close()

        val reopened = ChatStore(file)
        assertEquals("aabbcc", reopened.findMessage("private-1")?.conversationId)
        assertEquals("general", reopened.findMessage("general-1")?.conversationId)
        reopened.close()
    }

    @Test
    fun conversationsRequireExplicitOpeningOrMessagesAndKeepUnreadMarks() {
        val store = ChatStore(file)
        val base = System.currentTimeMillis() - 10_000L
        store.ensureConversation("peer-key", "Аня", "cid-9")

        assertEquals(listOf(ChatType.GENERAL, ChatType.PRIVATE), store.conversations.value.map { it.type })
        val private = store.conversations.value.single { it.id == "peer-key" }
        assertEquals("Аня", private.displayName)
        assertEquals("cid-9", private.cryptoId)
        assertEquals("peer-key", private.peerKeyHex)
        assertFalse(private.encrypted)
        assertEquals(0, private.unread)

        assertTrue(
            store.addMessage(
                message("p1", base + 1L, "привет").copy(
                    conversationId = "peer-key", delivery = "RECEIVED"
                )
            )
        )
        assertTrue(
            store.addMessage(message("g1", base + 2L, "общий").copy(delivery = "RECEIVED"))
        )
        assertTrue(
            store.addMessage(
                message("p2", base + 3L, "я ответил").copy(
                    conversationId = "peer-key", outgoing = true, delivery = "SENT"
                )
            )
        )

        var list = store.conversations.value
        assertEquals("general", list.first().id)
        assertEquals("общий", list.first().lastText)
        assertEquals(1, list.first().unread)
        val privateNow = list.single { it.id == "peer-key" }
        assertEquals("я ответил", privateNow.lastText)
        assertEquals(base + 3L, privateNow.lastTs)
        assertEquals(1, privateNow.unread)

        store.markConversationRead("peer-key")
        assertEquals(0, store.conversations.value.single { it.id == "peer-key" }.unread)
        assertTrue(
            store.addMessage(
                message("p3", base + 60_000L, "новое").copy(
                    conversationId = "peer-key", delivery = "RECEIVED"
                )
            )
        )
        assertEquals(1, store.conversations.value.single { it.id == "peer-key" }.unread)

        store.addPeer(
            ChatPeer("peer-key-2", "cid-10", ChatRole.PEER, base, "LAN", displayName = "Боря")
        )
        assertFalse(store.conversations.value.any { it.id == "peer-key-2" })
        store.ensureConversation("peer-key-2")
        val fromPeer = store.conversations.value.single { it.id == "peer-key-2" }
        assertEquals("Боря", fromPeer.displayName)
        assertEquals("cid-10", fromPeer.cryptoId)
        assertEquals(ChatType.PRIVATE, fromPeer.type)
        store.close()

        val reopened = ChatStore(file)
        list = reopened.conversations.value
        val restored = list.single { it.id == "peer-key" }
        assertEquals("Аня", restored.displayName)
        assertEquals("cid-9", restored.cryptoId)
        assertFalse(restored.encrypted)
        assertEquals(1, restored.unread)
        assertEquals("новое", restored.lastText)
        reopened.close()
    }

    @Test
    fun failedWriteDoesNotAcceptAnOutgoingQueueEntryOrAcknowledgeIncomingText() {
        // A regular file in the parent's place simulates unavailable storage even when run as root.
        file.writeText("not a directory")
        val store = ChatStore(java.io.File(file, "chat.txt"))
        val queued = message("retry", 5L).copy(conversationId = "bob", outgoing = true, wire = "sealed", delivery = "QUEUED")
        assertFalse(store.addMessage(queued))
        assertEquals(null, store.findMessage(queued.id))
        val sender = ChatPeer("alice", "a", ChatRole.PEER, 15L, "LAN")
        val received = queued.copy(outgoing = false, authorKeyHex = sender.publicKeyHex, conversationId = "alice", delivery = "RECEIVED")
        assertFalse(store.recordIncoming(received, sender))
        assertEquals(null, store.findMessage(received.id))
        assertEquals(0L, store.counters.value.received)
        store.close()
    }

    @Test
    fun historySendsPrivateWiresOnlyToTheirRecipient() {
        val store = ChatStore(file)
        store.addMessage(message("g1", 100L).copy(wire = "general-wire"))
        store.addMessage(message("b1", 101L).copy(conversationId = "b", outgoing = true, wire = "to-b"))
        store.addMessage(message("b2", 102L).copy(conversationId = "b", outgoing = false, wire = "from-b"))
        assertEquals(listOf("general-wire"), store.framesForHistory(0L, 10))
        assertEquals(listOf("general-wire"), store.framesForHistory(0L, 10, "c"))
        assertEquals(listOf("general-wire", "to-b"), store.framesForHistory(0L, 10, "b"))
        assertEquals(listOf("to-b"), store.framesForHistory(0L, 10, "b", includeGeneral = false))
        assertTrue(store.framesForHistory(0L, 10, includeGeneral = false).isEmpty())
        store.close()
    }

    private fun b64(value: String): String = java.util.Base64.getUrlEncoder().withoutPadding()
        .encodeToString(value.toByteArray(Charsets.UTF_8))

    @Test
    fun attachmentProgressUpdatesMessageItself() {
        val store = ChatStore(file)
        val msg = message("img-1", 100L).copy(
            attachment = com.zdtd.chat.core.ChatAttachment(
                id = "transfer-1", name = "photo.jpg", mime = "image/jpeg",
                sizeBytes = 1024L, chunksTotal = 2, chunksReceived = 0
            )
        )
        assertTrue(store.addMessage(msg))

        store.recordAttachment("transfer-1", 1, 2, "")
        assertEquals(1, store.messages.value.first().attachment?.chunksReceived)

        store.recordAttachment("transfer-1", 2, 2, "/tmp/photo.jpg")
        val updated = store.messages.value.first().attachment
        assertEquals(2, updated?.chunksReceived)
        assertEquals("/tmp/photo.jpg", updated?.localPath)
        assertEquals("photo.jpg", updated?.name)
        store.close()
    }

    @Test fun outgoingAttachmentProgressIsTransientAndOnlyFileReceiptConfirmsDelivery() {
        val store = ChatStore(file)
        val recipient = "ba".repeat(32)
        val msg = message("file-send", 100L).copy(
            outgoing = true, conversationId = recipient, delivery = "SENDING",
            attachment = ChatAttachment("transfer-send", "video.mp4", "video/mp4", 28_000, 2),
        )
        assertTrue(store.addMessage(msg))
        store.updateAttachmentSend(msg.id, 1)
        assertEquals(1, store.findMessage(msg.id)?.attachment?.chunksReceived)
        assertEquals(0, ChatStore(file).findMessage(msg.id)?.attachment?.chunksReceived)
        assertEquals("FAILED", ChatStore(file).findMessage(msg.id)?.delivery)
        store.updateAttachmentSend(msg.id, 2, "WAIT_ACK")
        store.updateDelivery(msg.id, "DELIVERED") // Ordinary text ACK ignored.
        store.updateAttachmentSend(msg.id, 0, "DELIVERED", confirmedBy = "dc".repeat(32))
        assertEquals("WAIT_ACK", store.findMessage(msg.id)?.delivery)
        assertEquals("SENT", ChatStore(file).findMessage(msg.id)?.delivery)
        store.updateAttachmentSend(msg.id, 0, "DELIVERED", confirmedBy = recipient)
        store.updateAttachmentSend(msg.id, 2, "SENT") // Sender completion cannot downgrade an early FILE receipt.
        val reopened = ChatStore(file).findMessage(msg.id)
        assertEquals("DELIVERED", reopened?.delivery)
        assertEquals(2, reopened?.attachment?.chunksReceived)
        store.close()
    }

    @Test fun v2AttachmentReceiptRequiresThePersistedFileDigestAndAddressedPeer() {
        val store = ChatStore(file)
        val recipient = "ba".repeat(32)
        val digest = "ab".repeat(32)
        val msg = message("file-v2", 100L).copy(
            outgoing = true, conversationId = recipient, delivery = "WAIT_ACK",
            attachment = ChatAttachment("file-id", "video.mp4", "video/mp4", 32_000_000L, 2, sha256 = digest),
        )
        assertTrue(store.addMessage(msg))
        assertEquals("FAILED", ChatStore(file).findMessage(msg.id)?.delivery)
        assertEquals(digest, ChatStore(file).findMessage(msg.id)?.attachment?.sha256)
        assertTrue(msg.attachment!!.previewDisabled)
        assertFalse(store.updateAttachmentSend(msg.id, 0, "DELIVERED", confirmedBy = recipient))
        assertFalse(store.updateAttachmentSend(msg.id, 0, "DELIVERED", confirmedBy = recipient, confirmedDigest = "dc".repeat(32)))
        assertFalse(store.updateAttachmentSend(msg.id, 0, "DELIVERED", confirmedBy = "dc".repeat(32), confirmedDigest = digest))
        assertEquals("WAIT_ACK", store.findMessage(msg.id)?.delivery)
        assertTrue(store.updateAttachmentSend(msg.id, 0, "DELIVERED", confirmedBy = recipient, confirmedDigest = digest))
        assertEquals("DELIVERED", ChatStore(file).findMessage(msg.id)?.delivery)
        store.close()
    }

    @Test
    fun selfConversationFromOldVersionIsHidden() {
        val store = ChatStore(file)
        val selfKey = "aa".repeat(32)
        store.addPeer(ChatPeer(selfKey, "selfcid", ChatRole.PEER, 1L, "LOCAL", isSelf = true))
        store.ensureConversation(selfKey, displayName = "Мой профиль", cryptoId = "selfcid")

        val conversations = store.conversations.value
        assertFalse(conversations.any { it.id == selfKey })
        assertTrue(conversations.any { it.id == "general" })
        store.close()
    }

    @Test
    fun legacySelfConversationIsMigratedToRealAuthor() {
        val selfKey = "aa".repeat(32)
        val peerKey = "bb".repeat(32)
        val store = ChatStore(file)
        store.addPeer(ChatPeer(selfKey, "self", ChatRole.PEER, 1L, "LOCAL", isSelf = true))
        store.addMessage(message("legacy-1", 100L).copy(conversationId = selfKey, authorKeyHex = peerKey))

        store.migrateIncomingConversations(selfKey)
        assertEquals(peerKey, store.messages.value.first().conversationId)
        assertTrue(store.conversations.value.any { it.id == peerKey })
        assertEquals(peerKey, ChatStore(file).messages.value.single().conversationId)
    }

    @Test
    fun historyBatchPersistsSortedAcceptedMessagesInOneCoherentSnapshot() {
        val store = ChatStore(file)
        val early = message("early", 10L).copy(delivery = "SYNCED")
        val privateMessage = message("private", 20L).copy(delivery = "SYNCED", conversationId = "aa", wire = "private-wire")
        val sameTimestamp = message("same-time", 20L).copy(delivery = "SYNCED")
        assertEquals(listOf(privateMessage, early, sameTimestamp),
            store.addSyncedMessages(listOf(privateMessage, early, early, sameTimestamp)))
        val snapshot = ChatStore(file).snapshots.value
        assertEquals(listOf(early, privateMessage, sameTimestamp), snapshot.messages)
        assertEquals(0L, snapshot.counters.received)
        assertEquals("bb", snapshot.conversations.single { it.id == "aa" }.cryptoId)
        assertTrue(snapshot.conversations.all { it.unread == 0 })
    }

    @Test
    fun failedReplaceDoesNotEvictHistoryAndMessagesCanBeRetried() {
        val store = ChatStore(file)
        val history = List(AutoConfig.MESSAGE_HISTORY_LIMIT) { message("saved-$it", it.toLong()).copy(delivery = "SYNCED") }
        assertEquals(history, store.addSyncedMessages(history))
        val backup = File(dir, "backup.txt")
        assertTrue(file.renameTo(backup))
        assertTrue(file.mkdir()) // A directory cannot atomically be replaced by a file.
        val newer = message("retry-sync", history.size.toLong()).copy(delivery = "SYNCED")
        val incoming = message("retry-incoming", history.size + 1L)
        val peer = ChatPeer("aa", "bb", ChatRole.PEER, 20L, "LAN")
        assertTrue(store.addSyncedMessages(listOf(newer)).isEmpty())
        assertFalse(store.recordIncoming(incoming, peer))
        assertEquals(history, store.snapshots.value.messages)
        assertEquals(0L, store.snapshots.value.counters.received)
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("messages.txt.tmp-") })

        assertTrue(file.delete())
        assertTrue(backup.renameTo(file))
        assertEquals(listOf(newer), store.addSyncedMessages(listOf(newer)))
        assertTrue(store.recordIncoming(incoming, peer))
        assertEquals(history.drop(2) + listOf(newer, incoming), ChatStore(file).messages.value)
    }

    @Test
    fun outgoingAndCounterArePersistedTogetherAndDuplicateDoesNotCount() {
        val store = ChatStore(file)
        val outgoing = message("outgoing", 1L).copy(outgoing = true, delivery = "LOCAL")
        assertTrue(store.recordOutgoing(outgoing))
        assertFalse(store.recordOutgoing(outgoing))
        val reopened = ChatStore(file).snapshots.value
        assertEquals(listOf(outgoing), reopened.messages)
        assertEquals(1L, reopened.counters.sent)
    }

    @Test
    fun presenceChangesDoNotRewriteConversationSummariesOrHistory() {
        val store = ChatStore(file)
        val old = ChatPeer("peer", "cid", ChatRole.PEER, 10L, "LAN", displayName = "Имя", profileVersion = 1L)
        store.addPeer(old)
        store.ensureConversation(old.publicKeyHex)
        val before = store.snapshots.value
        val updated = old.copy(lastSeenAtMs = 30L, transport = "YGG")
        store.addPeer(updated)
        store.addPeer(old) // Finishing an older frame on another worker should not roll back presence.
        val after = store.snapshots.value
        assertSame(before.conversations, after.conversations)
        assertEquals(listOf(updated), after.peers)
        assertEquals(listOf(old), ChatStore(file).peers.value)
    }

    @Test
    fun outgoingTransferPartsAndMessageAliasesSurviveRestart() {
        val store = ChatStore(file)
        val state = AttachmentTransferState("wire-1", "/tmp/payload", "ab".repeat(32), 3, "peer-key",
            java.util.BitSet().apply { set(0); set(1) }, outgoing = true, startedAtMs = 42L)
        assertTrue(store.recordAttachmentTransfer(state))
        assertFalse(store.recordAttachmentTransfer(state.copy(id = "", total = 0)))
        assertTrue(store.putMessageAlias("file-hash", "file-wire-1"))
        assertFalse(store.putMessageAlias("file-hash", "file-wire-1"))
        assertTrue(store.addMessage(message("file-wire-1", 10L).copy(outgoing = true)))
        store.close()

        val reopened = ChatStore(file)
        val restored = reopened.attachmentTransfer("wire-1", outgoing = true)!!
        assertEquals("wire-1", restored.id)
        assertEquals("/tmp/payload", restored.localPath)
        assertEquals("ab".repeat(32), restored.sha256)
        assertEquals(3, restored.total)
        assertEquals("peer-key", restored.conversationId)
        assertEquals(42L, restored.startedAtMs)
        assertTrue(restored.outgoing)
        assertEquals(setOf(0, 1), (0 until restored.total).filter { restored.parts[it] }.toSet())
        assertEquals(listOf(restored), reopened.outgoingAttachmentTransfers())
        assertTrue(reopened.incomingAttachmentTransfers().isEmpty())

        assertEquals("file-wire-1", reopened.findMessage("file-hash")?.id)
        assertTrue(reopened.addReaction("file-hash", ChatReaction("🔥", "peer-key"), false))
        assertEquals(listOf(ChatReaction("🔥", "peer-key")), reopened.findMessage("file-wire-1")?.reactions)

        assertTrue(reopened.markAttachmentTransferPart("wire-1", true, 2, persist = true))
        assertFalse(reopened.markAttachmentTransferPart("wire-1", true, 2, persist = true))
        assertFalse(reopened.markAttachmentTransferPart("wire-1", true, 7, persist = true))
        val loaded = ChatStore(file)
        assertEquals(setOf(0, 1, 2), (0 until 3).filter { loaded.attachmentTransfer("wire-1", true)!!.parts[it] }.toSet())
        assertTrue(loaded.forgetAttachmentTransfer("wire-1", true))
        assertNull(ChatStore(file).attachmentTransfer("wire-1", true))
        loaded.close()
        reopened.close()
    }

    @Test
    fun incomingTransferAndBrokenTransferLinesAreHandled() {
        val store = ChatStore(file)
        assertTrue(store.recordAttachmentTransfer(AttachmentTransferState("local-1", "/tmp/stage", "cd".repeat(32),
            2, "sender-key", java.util.BitSet().apply { set(1) }, outgoing = false)))
        store.close()

        file.appendText("T|broken\n", Charsets.UTF_8)
        file.appendText("R|%%%not-base64%%%|x\n", Charsets.UTF_8)
        val reopened = ChatStore(file)
        val saved = reopened.attachmentTransfer("local-1", outgoing = false)!!
        assertFalse(saved.outgoing)
        assertEquals(setOf(1), (0 until 2).filter { saved.parts[it] }.toSet())
        assertTrue(reopened.incomingAttachmentTransfers().isNotEmpty())
        assertTrue(reopened.outgoingAttachmentTransfers().isEmpty())
        reopened.close()
    }

    private fun message(id: String, timestampMs: Long, text: String = "text-$id"): ChatMessage =
        ChatMessage(
            id = id,
            authorKeyHex = "aa",
            authorCryptoId = "bb",
            authorRole = ChatRole.PEER,
            text = text,
            timestampMs = timestampMs,
            outgoing = false,
            delivery = "RECEIVED"
        )
}
