package com.zdtd.chat

import com.example.engine.YggCryptoEngine
import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.ChatFrame
import com.zdtd.chat.core.ChatContentCipher
import com.zdtd.chat.core.ContactInvitation
import com.zdtd.chat.core.ProtectedRoom
import com.zdtd.chat.core.RoomAvatar
import com.zdtd.chat.core.RoomMetadataChange
import com.zdtd.chat.core.RoomMetadataField
import com.zdtd.chat.core.RoomMetadataPacket
import com.zdtd.chat.core.PrivateOutbox
import com.zdtd.chat.core.OverlayDiscovery
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ChatProtocol
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatTransport
import com.zdtd.chat.core.ConversationCipher
import com.zdtd.chat.core.ConversationKeySync
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.core.FieldCodec
import com.zdtd.chat.core.IncomingFrame
import com.zdtd.chat.core.ForwardedFrame
import com.zdtd.chat.core.TransportStatus
import com.zdtd.chat.crypto.Ed25519
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** Проверки ViewModel на локальном store и фейковых транспортах. Verify самого ChatProtocol здесь не тестируется. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val mnemonic = List(12) { "mnemonic$it" }

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val app = RuntimeEnvironment.getApplication()
        File(app.filesDir, "zdtd_identity.txt").delete()
        File(app.filesDir, "zdtd_chat_store.txt").delete()
        File(app.filesDir, "zdtd_chat_store.txt.tmp").delete()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun roomRequiresAnInviteAndCannotBeReadAfterLeaving() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("LAN")
        vm.attachTransports(listOf(transport))
        val room = ProtectedRoom.create("Свой чат")
        val words = List(12) { "roompeer$it" }
        val peer = signingKey(words)
        fun inbound(text: String) = ChatProtocol.sign(ChatFrame("ROOM_MSG", AutoConfig.ROOM_ID,
            ChatProtocol.newId(), peer, "", room.seal(peer, text), System.currentTimeMillis(), ""), seedFor(words))
        runBlocking { transport.deliver(inbound("до входа")) }
        assertTrue(vm.uiState.value.conversations.none { it.id == room.id })
        assertEquals(null, vm.joinRoom("Свой чат", "неверный ключ"))
        assertEquals(room.id, vm.joinRoom("Свой чат", room.invite()))
        vm.openConversation(room.id)
        assertEquals(ChatType.ROOM, vm.uiState.value.conversations.single { it.id == room.id }.type)
        runBlocking { transport.deliver(inbound("только в комнате")) }
        assertEquals(listOf("только в комнате"), vm.uiState.value.messages.map { it.text })
        assertTrue(vm.sendRoomText(room.id, "мой ответ"))
        val sent = awaitRoomFrame(transport) { frame ->
            room.open(frame.fromKeyHex, checkNotNull(FieldCodec.decode(frame.text, 2))[1]) != null
        }
        assertFalse(sent.text.contains("мой ответ"))
        assertEquals("мой ответ", room.open(sent.fromKeyHex, FieldCodec.decode(sent.text, 2)!![1]))
        assertTrue(vm.leaveRoom(room.id))
        runBlocking { transport.deliver(inbound("после выхода")) }
        assertTrue(vm.uiState.value.conversations.none { it.id == room.id })
        assertFalse(vm.sendRoomText(room.id, "ушёл"))
    }

    @Test
    fun roomMetadataSurvivesRestartAndAnswersWithOriginalAuthor() {
        writeIdentity()
        val app = RuntimeEnvironment.getApplication()
        val vm = ChatViewModel(app)
        val transport = FakeTransport("LAN")
        vm.attachTransports(listOf(transport))
        val room = ProtectedRoom.create("Имя автора")
        val authorWords = List(12) { "roomauthor$it" }
        val author = signingKey(authorWords)
        val otherWords = List(12) { "roomrecipient$it" }
        val other = signingKey(otherWords)
        fun frame(words: List<String>, body: String) = ChatProtocol.sign(ChatFrame("ROOM_MSG", AutoConfig.ROOM_ID,
            ChatProtocol.newId(), signingKey(words), "", body, System.currentTimeMillis(), ""), seedFor(words))
        val stamp = (System.currentTimeMillis() - AutoConfig.MAX_PAST_SKEW_MS - 1_000L).coerceAtLeast(1L)
        val title = checkNotNull(RoomMetadataChange.sign(room.id, RoomMetadataField.NAME, stamp, author, "Старое общее имя", seedFor(authorWords)))
        val packet = frame(authorWords, room.sealMetadataUpdate(author, "", title))

        runBlocking { transport.deliver(packet) }
        assertTrue(vm.uiState.value.conversations.none { it.id == room.id })
        assertEquals(room.id, vm.joinRoom("Временное имя", room.invite()))
        assertEquals("Временное имя", vm.uiState.value.conversations.single { it.id == room.id }.displayName)
        runBlocking { transport.deliver(packet) }
        val raster = RoomAvatar.pack(IntArray(RoomAvatar.SIDE * RoomAvatar.SIDE) { 0xff007711.toInt() })!!
        assertTrue(vm.updateRoomMetadata(room.id, null, raster))
        assertTrue(vm.uiState.value.conversations.single { it.id == room.id }.avatarBase64.isNotEmpty())

        val reopened = ChatViewModel(app)
        val secondTransport = FakeTransport("LAN")
        reopened.attachTransports(listOf(secondTransport))
        reopened.openConversation(room.id)
        assertEquals("Старое общее имя", reopened.uiState.value.conversations.single { it.id == room.id }.displayName)
        assertTrue(reopened.uiState.value.conversations.single { it.id == room.id }.avatarBase64.isNotEmpty())
        assertTrue(reopened.uiState.value.messages.isEmpty())
        runBlocking { secondTransport.deliver(frame(otherWords, room.sealMetadataQuery(other))) }
        val replied = awaitRoomFrame(secondTransport) { reply ->
            val payload = checkNotNull(FieldCodec.decode(reply.text, 2))[1]
            val update = room.openMetadata(reply.fromKeyHex, reply.toKeyHex, payload) as? RoomMetadataPacket.Update
            reply.toKeyHex == other && update?.change?.field == RoomMetadataField.NAME
        }
        val response = room.openMetadata(replied.fromKeyHex, other, checkNotNull(FieldCodec.decode(replied.text, 2))[1]) as RoomMetadataPacket.Update
        assertEquals(author, response.change.revision.author)
        assertEquals(stamp, response.change.revision.timestampMs)
        assertTrue(reopened.updateRoomMetadata(room.id, "Моё новое имя", ""))
        runBlocking { secondTransport.deliver(packet) }
        assertEquals("Моё новое имя", reopened.uiState.value.conversations.single { it.id == room.id }.displayName)
        assertEquals("", reopened.uiState.value.conversations.single { it.id == room.id }.avatarBase64)
        assertTrue(reopened.leaveRoom(room.id))
        assertEquals(room.id, reopened.joinRoom("Снова локальное", room.invite()))
        assertEquals("Снова локальное", reopened.uiState.value.conversations.single { it.id == room.id }.displayName)
        reopened.attachTransports(emptyList())
        vm.attachTransports(emptyList())
    }

    @Test
    fun startsLocallyWithGenesisAnnouncements() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())

        val state = vm.uiState.value
        assertEquals("Авто-конфигурация…", state.statusText)
        assertEquals("Подключение…", state.connectionLabel)
        assertTrue(state.transports.isEmpty())
        assertEquals(0L, state.sentCount)
        assertEquals(0L, state.receivedCount)
        assertEquals(signingKey(mnemonic), vm.self.publicKeyHex)
        assertEquals(AutoConfig.cryptoIdFor(vm.self.publicKeyHex), vm.self.cryptoId)
        assertTrue(vm.self.isSelf)

        assertEquals(2, state.messages.size)
        assertTrue(
            state.messages.any {
                it.authorRole == ChatRole.ADMIN &&
                    it.text == "Пожалуйста, соблюдайте правила чата. Спасибо!"
            }
        )
        assertTrue(
            state.messages.any {
                it.authorRole == ChatRole.NODE &&
                    it.text == "Общий чат ZDT-D подключён. Настройки применяются автоматически."
            }
        )

        vm.clearHistory()
        assertTrue(vm.uiState.value.messages.isEmpty())
        assertEquals(vm.self, vm.uiState.value.self)
    }

    @Test
    fun sendTextSignsAndBroadcastsToAllTransports() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val first = FakeTransport("FAKE-1")
        val second = FakeTransport("FAKE-2")
        vm.attachTransports(listOf(first, second))

        vm.sendText("   привет   ")
        vm.sendText("   ")
        // Отправка уходит в Dispatchers.IO — ждём появления кадра, а не фиксированный сон.
        awaitSent(first, "MSG", 1)
        awaitSent(second, "MSG", 1)

        val firstMessages = first.sent.filter { it.type == "MSG" }
        val secondMessages = second.sent.filter { it.type == "MSG" }
        assertEquals(1, firstMessages.size)
        assertEquals(1, secondMessages.size)
        val frame = firstMessages.single()
        assertEquals("MSG", frame.type)
        assertEquals(AutoConfig.ROOM_ID, frame.room)
        assertEquals(vm.self.publicKeyHex, frame.fromKeyHex)
        assertEquals("", frame.toKeyHex)
        assertEquals("привет", com.zdtd.chat.core.ChatContentCipher.open(frame.text))
        assertTrue(ChatProtocol.verify(frame))

        awaitDelivery(vm, frame.id, "SENT")
        val state = vm.uiState.value
        assertEquals(1L, state.sentCount)
        assertTrue(
            state.messages.any {
                it.outgoing && it.text == "привет"
            }
        )
        assertTrue(first.started)
        assertTrue(second.started)
    }

    @Test
    fun signedIncomingMessageIsStoredAndCounted() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))

        val peerWords = List(12) { "peer$it" }
        val peerSeed = seedFor(peerWords)
        val peerKey = signingKey(peerWords)
        val frame = ChatProtocol.sign(
            ChatFrame(
                type = "MSG",
                room = AutoConfig.ROOM_ID,
                id = "incoming-1",
                fromKeyHex = peerKey,
                toKeyHex = "",
                text = "здравствуй",
                timestampMs = System.currentTimeMillis(),
                signature = ""
            ),
            peerSeed
        )
        runBlocking { transport.deliver(frame) }

        val state = vm.uiState.value
        assertEquals(1L, state.receivedCount)
        val stored = state.messages.single { it.id == "incoming-1" }
        assertEquals("здравствуй", stored.text)
        assertEquals(peerKey, stored.authorKeyHex)
        assertEquals(AutoConfig.cryptoIdFor(peerKey), stored.authorCryptoId)
        assertEquals(AutoConfig.roleFor(peerKey), stored.authorRole)
        assertFalse(stored.outgoing)
        assertTrue(state.onlinePeers.any { it.publicKeyHex == peerKey })
        assertTrue(state.onlineCount >= 1)
    }

    @Test
    fun forgedAndForeignFramesAreIgnored() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))

        val peerWords = List(12) { "peer$it" }
        val peerSeed = seedFor(peerWords)
        val peerKey = signingKey(peerWords)

        // Чужой room отбрасывается до проверки подписи.
        val foreignRoom = ChatProtocol.sign(
            ChatFrame("MSG", "other-room", "foreign", peerKey, "", "нет", 1L, ""), peerSeed
        )
        // Подпись не совпадает с ключом автора.
        val forged = ChatFrame(
            "MSG", AutoConfig.ROOM_ID, "forged", peerKey, "", "нет", 2L, "bad-signature"
        )
        // Кадр адресован другому участнику.
        val otherTarget = ChatProtocol.sign(
            ChatFrame("MSG", AutoConfig.ROOM_ID, "other-target", peerKey, "ff".repeat(32), "нет", 3L, ""),
            peerSeed
        )

        for (frame in listOf(foreignRoom, forged, otherTarget)) {
            runBlocking { transport.deliver(frame) }
        }

        assertEquals(0L, vm.uiState.value.receivedCount)
        assertFalse(vm.uiState.value.messages.any { it.id in setOf("foreign", "forged", "other-target") })
        assertFalse(vm.uiState.value.onlinePeers.any { it.publicKeyHex == peerKey })
    }

    @Test
    fun helloFromNewPeerAddsItAndGetsOneReply() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))

        val peerWords = List(12) { "hello$it" }
        val peerSeed = seedFor(peerWords)
        val peerKey = signingKey(peerWords)
        val hello = ChatProtocol.sign(
            ChatFrame("HELLO", AutoConfig.ROOM_ID, "hello-1", peerKey, "", "", System.currentTimeMillis(), ""), peerSeed
        )

        runBlocking {
            transport.deliver(hello)
            kotlinx.coroutines.delay(200)
        }

        val replies = transport.sent.filter { it.type == "HELLO" && it.toKeyHex == peerKey }
        assertEquals(1, replies.size)
        assertEquals(peerKey, replies[0].toKeyHex)
        assertEquals(vm.self.publicKeyHex, replies[0].fromKeyHex)
        assertTrue(ChatProtocol.verify(replies[0]))
        assertTrue(vm.uiState.value.onlinePeers.any { it.publicKeyHex == peerKey })

        // Повторный HELLO от уже известного ключа не вызывает ответ (защита от эха).
        val repeated = ChatProtocol.sign(hello.copy(id = "hello-2", timestampMs = System.currentTimeMillis()), peerSeed)
        runBlocking {
            transport.deliver(repeated)
            kotlinx.coroutines.delay(200)
        }
        assertEquals(1, transport.sent.count { it.type == "HELLO" && it.toKeyHex == peerKey })
    }

    @Test
    fun incomingMessageIsAcknowledged() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))

        val peerWords = List(12) { "ackpeer$it" }
        val peerSeed = seedFor(peerWords)
        val peerKey = signingKey(peerWords)
        val msg = ChatProtocol.sign(
            ChatFrame(
                "MSG", AutoConfig.ROOM_ID, "ack-target", peerKey, "", "привет",
                System.currentTimeMillis(), ""
            ),
            peerSeed
        )
        runBlocking {
            transport.deliver(msg)
            kotlinx.coroutines.delay(200)
        }

        val ack = transport.sent.singleOrNull { it.type == "ACK" }
        assertEquals(peerKey, ack?.toKeyHex)
        assertEquals("ack-target", ack?.text)
        assertTrue(ChatProtocol.verify(ack!!))
    }

    @Test
    fun ackMarksOutgoingMessageDelivered() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))

        vm.sendText("доставлено")
        runBlocking { kotlinx.coroutines.delay(200) }
        val outgoingId = transport.sent.first { it.type == "MSG" }.id
        awaitDelivery(vm, outgoingId, "SENT")

        val peerWords = List(12) { "ackpeer2$it" }
        val ack = ChatProtocol.sign(
            ChatFrame(
                "ACK", AutoConfig.ROOM_ID, "ack-id", signingKey(peerWords),
                vm.self.publicKeyHex, outgoingId, System.currentTimeMillis(), ""
            ),
            seedFor(peerWords)
        )
        runBlocking { transport.deliver(ack) }

        assertEquals("DELIVERED", vm.uiState.value.messages.first { it.id == outgoingId }.delivery)
    }

    @Test
    fun futureTimestampAndSelfFrameAreIgnored() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))

        val peerWords = List(12) { "skewpeer$it" }
        val future = ChatProtocol.sign(
            ChatFrame(
                "MSG", AutoConfig.ROOM_ID, "future", signingKey(peerWords), "",
                "из будущего", System.currentTimeMillis() + 3_600_000L, ""
            ),
            seedFor(peerWords)
        )
        val selfFrame = ChatProtocol.sign(
            ChatFrame(
                "MSG", AutoConfig.ROOM_ID, "self", vm.self.publicKeyHex, "",
                "я сам", System.currentTimeMillis(), ""
            ),
            seedFor(mnemonic)
        )
        runBlocking {
            transport.deliver(future)
            transport.deliver(selfFrame)
        }

        assertEquals(0L, vm.uiState.value.receivedCount)
        assertTrue(vm.uiState.value.messages.none { it.id == "future" || it.id == "self" })
    }

    @Test
    fun privateKeyMustBeConfirmedByItsIntendedPeerBeforeSending() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val peerWords = List(12) { "privatepeer$it" }
        val peerKey = signingKey(peerWords)
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))

        vm.openConversation(peerKey)
        fun security() = vm.uiState.value.conversations.single { it.id == peerKey }.security
        assertEquals(ConversationSecurity.NO_KEY, security())
        val exported = checkNotNull(vm.shareConversationKey(peerKey))
        assertTrue(exported.startsWith("ZDTC1-"))
        assertEquals(exported, vm.shareConversationKey(peerKey))
        assertEquals(ConversationSecurity.WAITING, security())
        assertTrue(vm.sendPrivateText(peerKey, "секретное сообщение"))
        assertEquals(PrivateOutbox.QUEUED, vm.uiState.value.messages.single { it.outgoing }.delivery)
        assertFalse(transport.sent.any { it.type == "MSG" })
        assertFalse(vm.setConversationKey(peerKey, exported + "x"))
        assertEquals(ConversationSecurity.WAITING, security())
        awaitSent(transport, ConversationKeySync.QUERY, 1)
        val query = transport.sent.single { it.type == ConversationKeySync.QUERY }
        assertEquals(peerKey, query.toKeyHex)
        assertTrue(ChatProtocol.verify(query))

        val key = checkNotNull(ConversationCipher.importKey(exported))
        val proof = ConversationKeySync.makeProof(key, AutoConfig.ROOM_ID, query.text, vm.self.publicKeyHex, peerKey)
        val reply = FieldCodec.encode(listOf(query.text, proof))
        fun inbound(type: String, body: String, from: List<String> = peerWords) = ChatProtocol.sign(
            ChatFrame(type, AutoConfig.ROOM_ID, ChatProtocol.newId(), signingKey(from), vm.self.publicKeyHex, body, System.currentTimeMillis(), ""),
            seedFor(from),
        )
        runBlocking { transport.deliver(inbound(ConversationKeySync.REPLY, reply, List(12) { "other$it" })) }
        assertEquals(ConversationSecurity.WAITING, security())
        runBlocking { transport.deliver(inbound(ConversationKeySync.REPLY, reply)) }
        assertEquals(ConversationSecurity.VERIFIED, security())

        awaitSent(transport, "MSG", 1)
        val outgoing = transport.sent.single { it.type == "MSG" }
        assertEquals("секретное сообщение", ConversationCipher.open(outgoing.text, key)?.let { FieldCodec.decode(it, 2)?.get(1) })
        assertEquals(null, ChatContentCipher.open(outgoing.text))

        val payload = FieldCodec.encode(listOf(peerKey, "входящее"))
        val weak = inbound("MSG", ChatContentCipher.seal(payload))
        val bad = inbound("MSG", ConversationCipher.seal(payload, ByteArray(32)))
        val good = inbound("MSG", ConversationCipher.seal(payload, key))
        runBlocking { transport.deliver(weak); transport.deliver(bad); transport.deliver(good) }
        assertEquals(listOf(good.id), vm.uiState.value.messages.filterNot { it.outgoing }.map { it.id })
        awaitSent(transport, "ACK", 1)
        assertEquals(good.id, transport.sent.single { it.type == "ACK" }.text)

        val reopened = ChatViewModel(RuntimeEnvironment.getApplication())
        reopened.openConversation(peerKey)
        assertEquals(ConversationSecurity.WAITING, reopened.uiState.value.conversations.single { it.id == peerKey }.security)
    }

    @Test fun crossedQrInvitesSurviveRestartAndConvergeWithoutManualKeyExchange() {
        val appA = testDevice("alice")
        val appB = testDevice("bob")
        val a1 = ChatViewModel(appA)
        val b1 = ChatViewModel(appB)
        val aCode = a1.issueContactCode()
        val bCode = b1.issueContactCode()
        val alice = a1.self.publicKeyHex
        val bob = b1.self.publicKeyHex
        assertEquals(bob, a1.acceptContactCode(bCode))
        assertEquals(alice, b1.acceptContactCode(aCode))

        // Recreate both instances before either side has received CONTACT_OK.
        val a = ChatViewModel(appA)
        val b = ChatViewModel(appB)
        a.openConversation(bob); b.openConversation(alice)
        val ta = FakeTransport("A"); val tb = FakeTransport("B")
        a.attachTransports(listOf(ta)); b.attachTransports(listOf(tb))
        awaitSent(ta, ContactInvitation.ACCEPT, 1); awaitSent(tb, ContactInvitation.ACCEPT, 1)
        runBlocking {
            tb.deliver(ta.sent.first { it.type == ContactInvitation.ACCEPT })
            ta.deliver(tb.sent.first { it.type == ContactInvitation.ACCEPT })
        }
        // A fresh challenge after both acceptances; delivery on different transports need not be ordered.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(16))
        a.openConversation(bob); b.openConversation(alice)
        assertEquals(a.shareConversationKey(bob), b.shareConversationKey(alice))
        runBlocking {
            var seenA = 0; var seenB = 0
            withTimeout(5_000) {
                while (a.uiState.value.conversations.none { it.id == bob && it.encrypted } ||
                    b.uiState.value.conversations.none { it.id == alice && it.encrypted }) {
                    val outA = ta.sent.toList().drop(seenA); seenA += outA.size
                    val outB = tb.sent.toList().drop(seenB); seenB += outB.size
                    outA.filter { it.type == ConversationKeySync.QUERY || it.type == ConversationKeySync.REPLY }.forEach { tb.deliver(it) }
                    outB.filter { it.type == ConversationKeySync.QUERY || it.type == ConversationKeySync.REPLY }.forEach { ta.deliver(it) }
                    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
                    a.openConversation(bob); b.openConversation(alice)
                    kotlinx.coroutines.delay(25)
                }
            }
        }
        assertEquals(null, a.uiState.value.qrRepairPeer)
        assertEquals(null, b.uiState.value.qrRepairPeer)
    }

    @Test fun offlineQueueSurvivesRestartLostAckAndWrongSender() {
        val appA = testDevice("outbox_A"); val appB = testDevice("outbox_B")
        val a1 = ChatViewModel(appA); val b = ChatViewModel(appB)
        val alice = a1.self.publicKeyHex; val bob = b.self.publicKeyHex
        a1.openConversation(bob)
        assertTrue(a1.sendPrivateText(bob, "увидимся при подключении"))
        val id = a1.uiState.value.messages.single().id
        val a = ChatViewModel(appA); a.openConversation(bob); b.openConversation(alice)
        assertEquals(PrivateOutbox.QUEUED, a.uiState.value.messages.single().delivery)
        val ta = FakeTransport("A"); val tb = FakeTransport("B")
        a.attachTransports(listOf(ta)); b.attachTransports(listOf(tb))
        val words = List(12) { "outbox_B$it" }
        val hello = ChatProtocol.sign(ChatFrame("HELLO", AutoConfig.ROOM_ID, ChatProtocol.newId(), bob, "", "", System.currentTimeMillis(), ""), seedFor(words))
        runBlocking { ta.deliver(hello) }
        awaitSent(ta, "MSG", 1)
        val wire = ta.sent.first { it.type == "MSG" && it.id == id }
        runBlocking { tb.deliver(wire); tb.deliver(wire) } // simulate redelivery after losing the first ACK
        awaitSent(tb, "ACK", 2)
        assertEquals(1, b.uiState.value.messages.count { it.id == id })
        val ack = tb.sent.last { it.type == "ACK" && it.text == id }
        val other = List(12) { "not_bob$it" }
        runBlocking { ta.deliver(ChatProtocol.sign(ack.copy(fromKeyHex = signingKey(other)), seedFor(other))) }
        assertFalse(a.uiState.value.messages.single().delivery == "DELIVERED")
        runBlocking { ta.deliver(ack) }
        assertEquals("DELIVERED", a.uiState.value.messages.single().delivery)
    }

    @Test fun consentingMiddlePeerCanCarryEncryptedTextAndReturnAcknowledgement() = runBlocking {
        val sender = ChatViewModel(testDevice("forwardAlice"))
        val middleApp = testDevice("forwardBob")
        val middle = ChatViewModel(middleApp)
        val recipient = ChatViewModel(testDevice("forwardCarol"))
        com.zdtd.chat.service.ChatSettings(middleApp).setRelay(true)
        val a = sender.self.publicKeyHex; val b = middle.self.publicKeyHex; val c = recipient.self.publicKeyHex
        val ta = FakeTransport("YGG"); val tb = FakeTransport("YGG"); val tc = FakeTransport("YGG")
        fun restricted(inbox: FakeTransport, neighbors: Map<String, FakeTransport>) = object : ChatTransport by inbox {
            override suspend fun send(frame: ChatFrame): Boolean {
                val other = neighbors[frame.toKeyHex] ?: return false
                inbox.sent.add(frame)
                other.deliver(frame)
                return true
            }
        }
        sender.attachTransports(listOf(restricted(ta, mapOf(b to tb))))
        middle.attachTransports(listOf(restricted(tb, mapOf(a to ta, c to tc))))
        recipient.attachTransports(listOf(restricted(tc, mapOf(b to tb))))
        fun hello(label: String, id: String) = ChatProtocol.sign(ChatFrame("HELLO", AutoConfig.ROOM_ID, ChatProtocol.newId(), id, "", "", System.currentTimeMillis(), ""),
            seedFor(List(12) { "$label$it" }))
        ta.deliver(hello("forwardBob", b)); tb.deliver(hello("forwardAlice", a))
        val key = ConversationCipher.exportKey(ConversationCipher.generateKey())
        assertTrue(recipient.setConversationKey(a, key))
        assertTrue(sender.setConversationKey(c, key))
        sender.openConversation(c); recipient.openConversation(a)
        withTimeout(6_000) { while (sender.uiState.value.conversations.none { it.id == c && it.encrypted }) kotlinx.coroutines.delay(25) }
        assertTrue(sender.sendPrivateText(c, "приватный текст"))
        withTimeout(9_000) { while (sender.uiState.value.messages.none { it.text == "приватный текст" && it.delivery == "DELIVERED" }) kotlinx.coroutines.delay(25) }
        assertEquals(1, recipient.uiState.value.messages.count { it.text == "приватный текст" })
        assertTrue(middle.uiState.value.conversations.none { it.id == a || it.id == c })
        assertTrue(tb.sent.any { it.type == ForwardedFrame.TYPE && it.toKeyHex == c })
        sender.attachTransports(emptyList()); middle.attachTransports(emptyList()); recipient.attachTransports(emptyList())
    }

    @Test fun editsAndTombstonesOnlyApplyToTheOriginalAuthorAndSurviveRestart() = runBlocking {
        val author = ChatViewModel(testDevice("editAuthor"))
        val recipientApp = testDevice("editRecipient")
        val recipient = ChatViewModel(recipientApp)
        val ta = FakeTransport("A"); val tb = FakeTransport("B")
        author.attachTransports(listOf(ta)); recipient.attachTransports(listOf(tb))
        author.sendText("исходное сообщение")
        awaitSent(ta, "MSG", 1)
        val original = ta.sent.first { it.type == "MSG" }
        assertTrue(author.changeOwnMessage(original.id, "исправленный текст"))
        awaitSent(ta, "MSG_EDIT", 1)
        val edit = ta.sent.first { it.type == "MSG_EDIT" }
        val impostor = List(12) { "impostor$it" }
        val forged = ChatProtocol.sign(edit.copy(fromKeyHex = signingKey(impostor)), seedFor(impostor))
        tb.deliver(forged); tb.deliver(original)
        assertTrue(recipient.uiState.value.messages.any { it.id == original.id && it.text == "исходное сообщение" })
        tb.deliver(edit)
        assertTrue(recipient.uiState.value.messages.any { it.id == original.id && it.text == "исправленный текст" })
        assertTrue(author.changeOwnMessage(original.id, null))
        awaitSent(ta, "MSG_DELETE", 1)
        tb.deliver(ta.sent.first { it.type == "MSG_DELETE" }); tb.deliver(edit); tb.deliver(original)
        val restored = ChatViewModel(recipientApp)
        val deleted = restored.uiState.value.messages.single { it.id == original.id }
        assertTrue(deleted.deleted)
        assertTrue(deleted.text.isEmpty() && deleted.wire.isEmpty())
        author.attachTransports(emptyList()); recipient.attachTransports(emptyList())
    }

    @Test fun remoteProfileUpdateOverridesSavedContactAliasAndRestoresAfterRestart() = runBlocking {
        val author = ChatViewModel(testDevice("profileAuthor"))
        val recipientApp = testDevice("profileRecipient")
        val recipient = ChatViewModel(recipientApp)
        val ta = FakeTransport("A"); val tb = FakeTransport("B")
        val peer = author.self.publicKeyHex
        recipient.openConversation(peer)
        author.attachTransports(listOf(ta)); recipient.attachTransports(listOf(tb))
        author.updateProfile("Новый профиль", "Занят", "")
        awaitSent(ta, "PROFILE", 1)
        tb.deliver(ta.sent.first { it.type == "PROFILE" })
        assertEquals("Новый профиль", recipient.uiState.value.conversations.single { it.id == peer }.displayName)
        val restored = ChatViewModel(recipientApp)
        val identity = restored.uiState.value.knownPeers.single { it.publicKeyHex == peer }
        assertEquals("Новый профиль", identity.displayName)
        assertEquals("Занят", identity.statusText)
        author.attachTransports(emptyList()); recipient.attachTransports(emptyList())
    }

    private fun testDevice(label: String): android.app.Application {
        val parent = RuntimeEnvironment.getApplication()
        val dir = java.nio.file.Files.createTempDirectory(parent.cacheDir.toPath(), label).toFile()
        File(dir, "zdtd_identity.txt").writeText(List(12) { "$label$it" }.joinToString(" "))
        return object : android.app.Application() {
            init { attachBaseContext(parent) }
            override fun getFilesDir(): File = dir
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences =
                parent.getSharedPreferences("${dir.name}_$name", mode)
        }
    }

    @Test fun signedIntroductionLearnsThirdNodeAcrossTransportsWithoutInventingPresence() {
        val vm = ChatViewModel(testDevice("discover"))
        val transport = FakeTransport("MQTT")
        val underlying = FakeTransport("YGG")
        val learned = java.util.concurrent.ConcurrentHashMap<String, String>()
        val overlay = object : ChatTransport by underlying, OverlayDiscovery {
            override fun localNodeKey() = "ab".repeat(32)
            override fun learnNode(author: String, node: String, seenAt: Long) { learned[author] = node }
        }
        vm.attachTransports(listOf(transport, overlay))
        val neighbor = List(12) { "neighbor$it" }; val third = List(12) { "third$it" }
        val thirdId = signingKey(third)
        val node = "cd".repeat(32)
        val hello = ChatProtocol.sign(ChatFrame("HELLO", AutoConfig.ROOM_ID, ChatProtocol.newId(), thirdId,
            "", node, System.currentTimeMillis(), ""), seedFor(third))
        fun relay(f: ChatFrame) = ChatProtocol.sign(ChatFrame("PEER_HINTS", AutoConfig.ROOM_ID, ChatProtocol.newId(), signingKey(neighbor),
            vm.self.publicKeyHex, ChatProtocol.encode(f), System.currentTimeMillis(), ""), seedFor(neighbor))
        runBlocking { transport.deliver(relay(hello.copy(text = "ef".repeat(32)))) }
        assertTrue(learned.isEmpty())
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
        // The relay rate limit is wall-clock based; use a second legitimate intermediary.
        val second = List(12) { "second$it" }
        val hints = ChatProtocol.sign(relay(hello).copy(fromKeyHex = signingKey(second)), seedFor(second))
        runBlocking { transport.deliver(hints) }
        assertEquals(node, learned[thirdId])
        assertFalse(vm.uiState.value.onlinePeers.any { it.publicKeyHex == thirdId })
        assertFalse(vm.uiState.value.conversations.any { it.id == thirdId })
        runBlocking { underlying.deliver(hello) }
        assertTrue(vm.uiState.value.onlinePeers.any { it.publicKeyHex == thirdId && it.transport == "YGG" })
    }

    @Test fun acceptedQrBootstrapsBothDirectionsWithoutBrokerLanOrPreviouslyKnownParticipants() = runBlocking {
        val a = ChatViewModel(testDevice("overlayAlice")); val appB = testDevice("overlayBob")
        val firstB = ChatViewModel(appB)
        val alice = a.self.publicKeyHex; val bob = firstB.self.publicKeyHex
        val nodeA = "ac".repeat(32); val nodeB = "db".repeat(32)
        val inA = FakeTransport("YGG"); val inB = FakeTransport("YGG")
        fun routed(inbox: FakeTransport, localNode: String, remoteNode: String, remoteAuthor: String, remote: FakeTransport) =
            object : ChatTransport by inbox, OverlayDiscovery {
                val routes = java.util.concurrent.ConcurrentHashMap<String, String>()
                override fun localNodeKey() = localNode
                override fun learnNode(author: String, node: String, seenAt: Long) { routes[author] = node }
                override suspend fun send(frame: ChatFrame): Boolean {
                    if (frame.toKeyHex != remoteAuthor || routes[remoteAuthor] != remoteNode) return false
                    remote.deliver(frame)
                    return true
                }
            }
        val ta = routed(inA, nodeA, nodeB, bob, inB)
        val tb = routed(inB, nodeB, nodeA, alice, inA)
        a.attachTransports(listOf(ta))
        val code = a.issueContactCode()
        val invite = checkNotNull(ContactInvitation.parse(code, System.currentTimeMillis()))
        assertEquals(nodeA, invite.overlayNode)

        val bobSeed = seedFor(List(12) { "overlayBob$it" })
        val invalid = ChatProtocol.sign(ChatFrame(ContactInvitation.ACCEPT, AutoConfig.ROOM_ID, ChatProtocol.newId(), bob, alice,
            FieldCodec.encode(listOf(invite.id, "0".repeat(64), nodeB)), System.currentTimeMillis(), ""), bobSeed)
        inA.deliver(invalid)
        assertTrue(ta.routes.isEmpty())
        assertEquals(alice, firstB.acceptContactCode(code))
        val b = ChatViewModel(appB) // no in-memory route survives the scanner restart
        b.attachTransports(listOf(tb))
        a.openConversation(bob); b.openConversation(alice)
        withTimeout(5_000) {
            while (a.uiState.value.conversations.none { it.id == bob && it.encrypted } || b.uiState.value.conversations.none { it.id == alice && it.encrypted }) {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
                a.openConversation(bob); b.openConversation(alice)
                kotlinx.coroutines.delay(25)
            }
        }
        assertEquals(nodeB, ta.routes[bob]); assertEquals(nodeA, tb.routes[alice])
        assertTrue(b.sendPrivateText(alice, "через оверлей"))
        withTimeout(5_000) {
            while (b.uiState.value.messages.none { it.text == "через оверлей" && it.delivery == "DELIVERED" }) kotlinx.coroutines.delay(25)
        }
        assertEquals(1, a.uiState.value.messages.count { it.text == "через оверлей" && !it.outgoing })
        a.attachTransports(emptyList()); b.attachTransports(emptyList())
    }

    @Test fun qrRepairCannotReplaceManualKeyWithoutBothUsersConsent() {
        val a = ChatViewModel(testDevice("repairA")); val b = ChatViewModel(testDevice("repairB"))
        val alice = a.self.publicKeyHex; val bob = b.self.publicKeyHex
        val manualA = checkNotNull(a.shareConversationKey(bob)); val manualB = checkNotNull(b.shareConversationKey(alice))
        val code = a.issueContactCode()
        assertEquals(null, b.acceptContactCode(code))
        assertEquals(manualB, b.shareConversationKey(alice))
        assertEquals(alice, b.repairContactCode(code))
        val ta = FakeTransport("A"); val tb = FakeTransport("B")
        a.attachTransports(listOf(ta)); b.attachTransports(listOf(tb))
        awaitSent(tb, ContactInvitation.ACCEPT, 1)
        runBlocking { ta.deliver(tb.sent.first { it.type == ContactInvitation.ACCEPT }) }
        assertEquals(bob, a.uiState.value.qrRepairPeer)
        assertEquals(manualA, a.shareConversationKey(bob))
        a.resolveContactRepair(bob, true)
        assertEquals(b.shareConversationKey(alice), a.shareConversationKey(bob))
        assertFalse(a.uiState.value.conversations.single { it.id == bob }.encrypted)
    }

    @Test
    fun discoveryDoesNotCreatePrivateChatButFirstValidPrivateMessageDoes() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))
        val words = List(12) { "discovered$it" }
        val peer = signingKey(words)
        fun frame(type: String, to: String, text: String) = ChatProtocol.sign(
            ChatFrame(type, AutoConfig.ROOM_ID, ChatProtocol.newId(), peer, to, text, System.currentTimeMillis(), ""), seedFor(words),
        )
        runBlocking { transport.deliver(frame("HELLO", "", "")) }
        assertTrue(vm.uiState.value.knownPeers.any { it.publicKeyHex == peer })
        assertFalse(vm.uiState.value.conversations.any { it.id == peer })
        runBlocking { transport.deliver(frame("MSG", vm.self.publicKeyHex, ChatContentCipher.seal(FieldCodec.encode(listOf(peer, "Личное"))))) }
        assertEquals("Личное", vm.uiState.value.conversations.single { it.id == peer }.lastText)
    }

    @Test
    fun leavingCommunityStopsPublicTrafficButKeepsPrivateMessagesAndLocalHistory() = runBlocking {
        val app = testDevice("subscription")
        val vm = ChatViewModel(app)
        val transport = FakeTransport("LAN")
        vm.attachTransports(listOf(transport))
        val settings = com.zdtd.chat.service.ChatSettings(app)
        val words = List(12) { "communityPeer$it" }
        val key = signingKey(words)
        fun message(to: String, text: String): ChatFrame {
            val body = if (to.isEmpty()) text else FieldCodec.encode(listOf(key, text))
            return ChatProtocol.sign(ChatFrame("MSG", AutoConfig.ROOM_ID, ChatProtocol.newId(), key, to,
                ChatContentCipher.seal(body), System.currentTimeMillis(), ""), seedFor(words))
        }
        transport.deliver(message("", "будет в истории"))
        settings.setCommunity(false)
        assertFalse(vm.uiState.value.communityJoined)
        assertFalse(vm.uiState.value.conversations.any { it.id == "general" })
        assertFalse(vm.openNotificationChat("general"))
        vm.sendText("не отправляется")
        transport.deliver(message("", "пропущено"))
        transport.deliver(message(vm.self.publicKeyHex, "получено лично"))
        assertEquals("получено лично", vm.uiState.value.conversations.single { it.id == key }.lastText)
        assertFalse(transport.sent.any { it.type == "MSG" })
        settings.setCommunity(true)
        assertTrue(vm.uiState.value.messages.any { it.text == "будет в истории" })
        assertFalse(vm.uiState.value.messages.any { it.text in setOf("пропущено", "не отправляется") })
        vm.attachTransports(emptyList())
        assertEquals(0, vm.uiState.value.onlineCount)
    }

    @Test
    fun peerWithImportedKeyRepliesWithProofButDoesNotConfirmItself() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))
        val words = List(12) { "keyrequest$it" }
        val peer = signingKey(words)
        val key = ConversationCipher.generateKey()
        assertTrue(vm.setConversationKey(peer, ConversationCipher.exportKey(key)))
        val token = ChatProtocol.newId()
        val query = ChatProtocol.sign(
            ChatFrame(ConversationKeySync.QUERY, AutoConfig.ROOM_ID, ChatProtocol.newId(), peer,
                vm.self.publicKeyHex, token, System.currentTimeMillis(), ""), seedFor(words),
        )
        runBlocking { transport.deliver(query) }
        awaitSent(transport, ConversationKeySync.REPLY, 1)
        val reply = transport.sent.single { it.type == ConversationKeySync.REPLY }
        assertTrue(ChatProtocol.verify(reply))
        assertEquals(peer, reply.toKeyHex)
        assertEquals(listOf(token, ConversationKeySync.makeProof(key, AutoConfig.ROOM_ID, token, peer, vm.self.publicKeyHex)),
            FieldCodec.decode(reply.text, 2))
        assertEquals(ConversationSecurity.WAITING, vm.uiState.value.conversations.single { it.id == peer }.security)
    }

    @Test
    fun reactionIsStoredInMessage() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val peerWords = List(12) { "reactpeer$it" }
        val peerSeed = seedFor(peerWords)
        val peerKey = signingKey(peerWords)
        val transport = FakeTransport("FAKE")
        vm.attachTransports(listOf(transport))
        val msg = ChatProtocol.sign(
            ChatFrame(
                "MSG", AutoConfig.ROOM_ID, "react-target", peerKey, "", "привет",
                System.currentTimeMillis(), ""
            ),
            peerSeed
        )
        runBlocking { transport.deliver(msg) }

        vm.react("react-target", "🔥")
        runBlocking { kotlinx.coroutines.delay(200) }
        val reactions = vm.uiState.value.messages.first { it.id == "react-target" }.reactions
        assertTrue(reactions.any { it.emoji == "🔥" && it.authorKeyHex == vm.self.publicKeyHex })
        assertTrue(transport.sent.any { it.type == "REACTION" })
    }

    @Test
    fun fileTransferDeliversBytesAndLocalPathToReceiver() {
        writeIdentity()
        val sender = ChatViewModel(RuntimeEnvironment.getApplication())
        // Разные идентичности и хранилища: иначе второй VM видит кадры первого как «свои».
        val ctx = RuntimeEnvironment.getApplication()
        File(ctx.filesDir, "zdtd_identity.txt").writeText(List(12) { "recv$it" }.joinToString(" "), Charsets.UTF_8)
        File(ctx.filesDir, "zdtd_chat_store.txt").delete()
        val receiver = ChatViewModel(RuntimeEnvironment.getApplication())
        val out = FakeTransport("SENDER")
        val inbound = FakeTransport("RECEIVER")
        sender.attachTransports(listOf(out))
        receiver.attachTransports(listOf(inbound))
        runBlocking { kotlinx.coroutines.delay(200) }

        val image = BufferedImage(160, 160, BufferedImage.TYPE_INT_RGB)
        val random = java.util.Random(74)
        for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, random.nextInt())
        val payload = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        val source = File(RuntimeEnvironment.getApplication().cacheDir, "photo.png")
        source.writeBytes(payload)

        sender.sendImage(android.net.Uri.fromFile(source))
        runBlocking { kotlinx.coroutines.delay(1200) }
        val frames = out.sent.filter { it.type == "FILE" }
        assertTrue(frames.all { ChatProtocol.encode(it).toByteArray(Charsets.UTF_8).size <= 65_507 })
        val probe = frames.first()
        val decoded = com.zdtd.chat.core.ChatProtocol.decode(com.zdtd.chat.core.ChatProtocol.encode(probe), com.zdtd.chat.core.AutoConfig.ROOM_ID)
        val opened = com.zdtd.chat.core.ChatContentCipher.open(probe.text)
        assertTrue(frames.isNotEmpty())

        runBlocking {
            for (frame in frames) inbound.deliver(frame)
            kotlinx.coroutines.delay(300)
        }

        val received = receiver.uiState.value.messages.filter { it.attachment != null }
        assertTrue(received.isNotEmpty())
        val attachment = received.first().attachment!!
        assertEquals(payload.size.toLong(), attachment.sizeBytes)
        assertEquals(attachment.chunksTotal, attachment.chunksReceived)
        assertTrue(attachment.localPath.isNotBlank())
        org.junit.Assert.assertArrayEquals(payload, File(attachment.localPath).readBytes())
    }

    @Test fun malformedImageIsNotGivenALocalPathAndShowsWarning() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("MEDIA")
        vm.attachTransports(listOf(transport))
        val words = List(12) { "media$it" }
        val id = ChatProtocol.newId()
        val bytes = "not a real jpeg".toByteArray()
        val payload = FieldCodec.encode(listOf(id, "photo.jpg", "image/jpeg", bytes.size.toString(), "0", "1",
            java.util.Base64.getEncoder().encodeToString(bytes)))
        val frame = ChatProtocol.sign(ChatFrame("FILE", AutoConfig.ROOM_ID, ChatProtocol.newId(), signingKey(words), "",
            ChatContentCipher.seal(payload), System.currentTimeMillis(), ""), seedFor(words))
        runBlocking { transport.deliver(frame); kotlinx.coroutines.delay(300) }
        val stored = vm.uiState.value.messages.single { it.attachment != null }.attachment!!
        assertTrue(stored.warning.isNotBlank())
        assertTrue(stored.localPath.isBlank())
    }

    @Test fun privateInlineFileFallsBackAndNeedsAReceiptFromTheRecipient() {
        val sender = ChatViewModel(testDevice("fileSender"))
        val receiverApp = testDevice("fileReceiver")
        val receiver = ChatViewModel(receiverApp)
        val broker = FakeTransport("MQTT", acceptFiles = false)
        val alternate = FakeTransport("LAN")
        val inbound = FakeTransport("RECEIVER")
        sender.attachTransports(listOf(alternate, broker))
        receiver.attachTransports(listOf(inbound))
        sender.openConversation(receiver.self.publicKeyHex)
        receiver.openConversation(sender.self.publicKeyHex)

        val payload = ByteArray(18_000) { it.toByte() }
        val source = File(receiverApp.cacheDir, "inline-file.bin").apply { writeBytes(payload) }
        sender.sendFile(android.net.Uri.fromFile(source), receiver.self.publicKeyHex)
        awaitSent(alternate, "FILE", 1)
        val data = alternate.sent.single { it.type == "FILE" }
        assertEquals(data, broker.sent.single { it.type == "FILE" })
        val outgoing = sender.uiState.value.messages.single { it.attachment != null }
        assertEquals(1, outgoing.attachment?.chunksTotal)
        assertFalse(outgoing.delivery == "DELIVERED")

        runBlocking { inbound.deliver(data) }
        val stored = receiver.uiState.value.messages.single { it.attachment != null }.attachment!!
        org.junit.Assert.assertArrayEquals(payload, File(stored.localPath).readBytes())
        assertFalse(File(File(receiverApp.cacheDir, "attachment-parts"), stored.id).exists())
        awaitSent(inbound, "FILE", 1)
        val receipt = inbound.sent.single { it.type == "FILE" }
        val stranger = List(12) { "fileStranger$it" }
        val forged = ChatProtocol.sign(receipt.copy(fromKeyHex = signingKey(stranger)), seedFor(stranger))
        runBlocking { alternate.deliver(forged) }
        assertFalse(sender.uiState.value.messages.single { it.id == outgoing.id }.delivery == "DELIVERED")

        runBlocking { alternate.deliver(receipt) }
        awaitDelivery(sender, outgoing.id, "DELIVERED")
    }

    @Test fun qrCanConfigureOnlyItsFirstRecipientAndStillNeedsProof() {
        writeIdentity()
        val vm = ChatViewModel(RuntimeEnvironment.getApplication())
        val transport = FakeTransport("QR")
        vm.attachTransports(listOf(transport))
        val invitation = checkNotNull(ContactInvitation.parse(vm.issueContactCode(), System.currentTimeMillis()))
        fun acceptance(words: List<String>): ChatFrame {
            val peer = signingKey(words)
            return ChatProtocol.sign(ChatFrame(ContactInvitation.ACCEPT, AutoConfig.ROOM_ID, ChatProtocol.newId(), peer,
                vm.self.publicKeyHex, FieldCodec.encode(listOf(invitation.id, invitation.acceptance(peer))), System.currentTimeMillis(), ""), seedFor(words))
        }
        val first = acceptance(List(12) { "firstqr$it" })
        val second = acceptance(List(12) { "otherqr$it" })
        runBlocking { transport.deliver(first); transport.deliver(second) }
        assertEquals(ConversationSecurity.WAITING, vm.uiState.value.conversations.single { it.id == first.fromKeyHex }.security)
        assertTrue(vm.uiState.value.conversations.none { it.id == second.fromKeyHex })
        val exported = ConversationCipher.importKey(checkNotNull(vm.shareConversationKey(first.fromKeyHex)))
        org.junit.Assert.assertArrayEquals(invitation.keyFor(first.fromKeyHex), exported)
    }

    private fun awaitSent(transport: FakeTransport, type: String, count: Int, timeoutMs: Long = 4000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (transport.sent.count { it.type == type } >= count) return
            Thread.sleep(50)
        }
        assertEquals(count, transport.sent.count { it.type == type })
    }

    private fun awaitRoomFrame(transport: FakeTransport, predicate: (ChatFrame) -> Boolean): ChatFrame {
        val deadline = System.currentTimeMillis() + 4000L
        do {
            transport.sent.firstOrNull { it.type == "ROOM_MSG" && predicate(it) }?.let { return it }
            Thread.sleep(50)
        } while (System.currentTimeMillis() < deadline)
        error("Ожидаемый кадр комнаты не отправлен")
    }

    private fun awaitDelivery(vm: ChatViewModel, id: String, expected: String, timeoutMs: Long = 3000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val message = vm.uiState.value.messages.firstOrNull { it.id == id }
            if (message?.delivery == expected) return
            Thread.sleep(50)
        }
        val actual = vm.uiState.value.messages.firstOrNull { it.id == id }?.delivery
        assertEquals(expected, actual)
    }

    private fun writeIdentity() {
        File(RuntimeEnvironment.getApplication().filesDir, "zdtd_identity.txt")
            .writeText(mnemonic.joinToString(" "), Charsets.UTF_8)
    }

    private fun seedFor(words: List<String>): ByteArray =
        YggCryptoEngine.sha256Bytes(
            ("zdtd-sign:v1:" + words.joinToString(" ")).toByteArray(Charsets.UTF_8)
        )

    private fun signingKey(words: List<String>): String =
        Ed25519.publicKeyFromSeed(seedFor(words)).joinToString("") { "%02x".format(it) }

    private class FakeTransport(override val name: String, private val acceptFiles: Boolean = true) : ChatTransport {
        private val incomingFrames = Channel<Pair<IncomingFrame, CompletableDeferred<Unit>>>(Channel.BUFFERED)
        private val statusFlow = MutableStateFlow(TransportStatus(name, true, "тест"))

        val sent = CopyOnWriteArrayList<ChatFrame>()
        var started: Boolean = false
        var stopped: Boolean = false

        override val incoming: Flow<IncomingFrame> = flow {
            for ((frame, handled) in incomingFrames) {
                emit(frame)
                handled.complete(Unit)
            }
        }
        override val status: Flow<TransportStatus> = statusFlow

        override suspend fun start() {
            started = true
        }

        override fun stop() {
            stopped = true
        }

        override suspend fun send(frame: ChatFrame): Boolean {
            sent.add(frame)
            return frame.type != "FILE" || acceptFiles
        }

        suspend fun deliver(frame: ChatFrame) {
            val handled = CompletableDeferred<Unit>()
            incomingFrames.send(IncomingFrame(frame, name) to handled)
            withTimeout(5_000L) { handled.await() }
        }
    }
}
