package com.zdtd.chat

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.engine.YggCryptoEngine
import com.zdtd.chat.call.RtcCalls
import com.zdtd.chat.core.CallSignal
import com.zdtd.chat.core.ForwardedFrame
import com.zdtd.chat.core.ForwardLeg
import com.zdtd.chat.core.PeerForwarding
import com.zdtd.chat.service.ChatNotifications
import com.zdtd.chat.service.ChatSettings
import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.AttachmentWire
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.ChatContentCipher
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatFrame
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatProtocol
import com.zdtd.chat.core.ChatReaction
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.ChatTransport
import com.zdtd.chat.core.ContactInvitation
import com.zdtd.chat.core.ConversationCipher
import com.zdtd.chat.core.ConversationKeySync
import com.zdtd.chat.core.ConversationSecurity
import com.zdtd.chat.core.DirectAttachmentTransport
import com.zdtd.chat.core.FieldCodec
import com.zdtd.chat.core.IncomingFrame
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.PeerLatency
import com.zdtd.chat.core.PeerProbeBook
import com.zdtd.chat.core.ProtectedRoom
import com.zdtd.chat.core.RoomMetadataChange
import com.zdtd.chat.core.RoomMetadataField
import com.zdtd.chat.core.RoomMetadataPacket
import com.zdtd.chat.core.PrivateOutbox
import com.zdtd.chat.core.CommunityRoutes
import com.zdtd.chat.core.OverlayDiscovery
import com.zdtd.chat.core.TransportStatus
import com.zdtd.chat.crypto.Ed25519
import com.zdtd.chat.store.AccountIdentity
import com.zdtd.chat.store.ChatStore
import com.zdtd.chat.store.RelayCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/** Профиль пользователя: всё редактируется в приложении, но не является «настройкой сети». */
data class ProfileData(
    val displayName: String = "Пользователь",
    val statusText: String = "",
    val avatarBase64: String = "",
    val version: Long = 0L
)

/** Всё, что нужно экрану чата. Формируется из store, статусов транспортов и таймера. */
data class ChatUiState(
    val self: ChatPeer,
    val messages: List<ChatMessage>,
    val onlinePeers: List<ChatPeer>,
    val onlineCount: Int,
    val transports: List<TransportStatus>,
    val connectionLabel: String,
    val sentCount: Long,
    val receivedCount: Long,
    val uptimeMs: Long,
    val statusText: String,
    val peerCount: Int,
    val me: ProfileData = ProfileData(),
    val conversations: List<ChatConversation> = emptyList(),
    val activeConversationId: String = "general",
    val knownPeers: List<ChatPeer> = onlinePeers,
    val attachmentNotice: String = "",
    val peerLatencies: Map<String, PeerLatency> = emptyMap(),
    val pollingPeers: Boolean = false,
    val qrRepairPeer: String? = null,
    val communityJoined: Boolean = true,
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val profileFile = File(application.filesDir, "zdtd_profile.txt")
    private val attachmentsDir = File(application.filesDir, "attachments")
    private val attachmentSends = Semaphore(2)
    private val attachmentReceipts = ConcurrentHashMap<String, Long>()
    private val incomingPartsDir = File(application.cacheDir, "attachment-parts")
    private val keysDir = File(application.filesDir, "keys")
    private val keyLock = Any()
    private class StoredKey(val bytes: ByteArray?) {
        val sync = bytes?.let(::ConversationKeySync)
    }
    private data class SendPolicy(val key: ByteArray?) {
        fun seal(text: String): String = key?.let { ConversationCipher.seal(text, it) } ?: ChatContentCipher.seal(text)
    }
    private val keys = HashMap<String, StoredKey?>()
    private val answeredChecks = LinkedHashMap<String, Long>()
    private data class IssuedInvite(val invite: ContactInvitation, val code: String, var recipient: String? = null)
    private data class PendingInvite(val invite: ContactInvitation, var lastSent: Long? = null)
    private val issuedInvites = LinkedHashMap<String, IssuedInvite>()
    private val pendingInvites = LinkedHashMap<String, PendingInvite>()
    private var repairOffer: Pair<String, String>? = null // (offer id, signed recipient)
    private var refusedOffer: Pair<String, String>? = null

    private val mnemonic: List<String> = AccountIdentity(application).loadOrCreateMnemonic()
    private val signSeed: ByteArray =
        YggCryptoEngine.sha256Bytes(("zdtd-sign:v1:" + mnemonic.joinToString(" ")).toByteArray(Charsets.UTF_8))
    private val signingPublicKeyHex: String = Ed25519.publicKeyFromSeed(signSeed).toLowerHex()
    private val pairing = application.getSharedPreferences("pairing_$signingPublicKeyHex", Context.MODE_PRIVATE)
    private val savedRoutes = application.getSharedPreferences("community_routes_$signingPublicKeyHex", Context.MODE_PRIVATE)

    private var profile: ProfileData = loadProfile()
    val self: ChatPeer = ChatPeer(
        publicKeyHex = signingPublicKeyHex,
        cryptoId = AutoConfig.cryptoIdFor(signingPublicKeyHex),
        role = AutoConfig.roleFor(signingPublicKeyHex),
        lastSeenAtMs = System.currentTimeMillis(),
        transport = "LOCAL",
        isSelf = true,
        displayName = profile.displayName,
        statusText = profile.statusText,
        avatarBase64 = profile.avatarBase64,
        profileVersion = profile.version
    )

    fun currentMnemonic(): List<String> = mnemonic.toList()

    private val callController = lazy {
        RtcCalls(application, viewModelScope, self.publicKeyHex,
            titleFor = { key, group ->
                if (group) rooms[key]?.name ?: "Закрытый чат"
                else uiState.value.conversations.firstOrNull { it.id == key }?.displayName?.takeUnless(String::isBlank)
                    ?: store.peers.value.firstOrNull { it.publicKeyHex == key }?.displayName?.takeUnless(String::isBlank)
                    ?: "Собеседник"
            }, send = ::sendCallSignal)
    }
    internal val calls by callController

    internal fun startCall(id: String) {
        if (rooms.containsKey(id)) calls.join(id)
        else if (security(id) == ConversationSecurity.VERIFIED) calls.startPrivate(id)
    }

    private fun callKey(scope: String, peer: String): ByteArray? =
        if (scope == CallSignal.PRIVATE_SCOPE) synchronized(keyLock) {
            if (validPeerKey(peer)) storedKey(peer)?.bytes else null
        } else rooms[scope]?.callControlKey()

    private fun sendCallSignal(to: String, signal: CallSignal) {
        val secret = callKey(signal.scope, to) ?: return
        val sealed = signal.seal(self.publicKeyHex, to, secret) ?: return
        signedFrame(CallSignal.TYPE, sealed, to)?.let { dispatchSigned(it) }
    }

    private val store = ChatStore(File(application.filesDir, "zdtd_chat_store.txt"))

    private val _uiState = MutableStateFlow(
        ChatUiState(
            self = self,
            messages = emptyList(),
            onlinePeers = emptyList(),
            onlineCount = 0,
            transports = emptyList(),
            connectionLabel = "Подключение…",
            sentCount = 0L,
            receivedCount = 0L,
            uptimeMs = 0L,
            statusText = "Авто-конфигурация…",
            peerCount = 0,
            me = profile
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _activeConversationId = MutableStateFlow("general")
    val activeConversationId: StateFlow<String> = _activeConversationId.asStateFlow()

    private val statusById = ConcurrentHashMap<String, TransportStatus>()
    private val helloReplyAtMs = ConcurrentHashMap<String, Long>()
    private val historyRequestedFrom = ConcurrentHashMap<String, Long>()
    private val pingReplies = ConcurrentHashMap<String, Long>()
    private val probes = PeerProbeBook()
    private val communityRoutes = CommunityRoutes()
    private val hintsSent = ConcurrentHashMap<String, Long>()
    private val hintsReceived = ConcurrentHashMap<String, Long>()
    private val outbox = PrivateOutbox()
    private val forwarding = PeerForwarding()
    private val settings = ChatSettings(application)
    private val relayCache = RelayCache(File(application.cacheDir, "relay-outbox-v1"))
    private fun relayLimitBytes(mib: Int) = mib * 1024L * 1024L
    private data class Mutation(val id: String, val chat: String, val author: String, val frame: ChatFrame, val text: String?)
    private val earlyMutations = LinkedHashMap<Triple<String, String, String>, Mutation>()
    @Volatile private var connectedSince = 0L
    @Volatile private var pollStartedAt = -60_000L
    private val roomPrefs = application.getSharedPreferences("protected_rooms", Context.MODE_PRIVATE)
    private val roomLock = Any()
    private val rooms = ConcurrentHashMap<String, ProtectedRoom>()
    private val roomMetadataReplies = ConcurrentHashMap<String, Long>()
    private var roomMetadataSyncJob: Job? = null
    private val profileSentAtMs = ConcurrentHashMap<String, Long>()
    private val historyRespondedAtMs = ConcurrentHashMap<String, Long>()
    private data class IncomingTransfer(val name: String, val mime: String, val size: Long, val total: Int, val conversation: String,
        val parts: MutableSet<Int> = HashSet(), var touched: Long = SystemClock.elapsedRealtime())
    private val transferParts = HashMap<String, IncomingTransfer>()
    private val fileIO = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var attachmentNotice = ""
    private val historyVotes = ConcurrentHashMap<String, ConcurrentHashMap<String, MutableSet<String>>>()
    private var lastHistoryRequestAtMs = 0L
    @Volatile private var transports: List<ChatTransport> = emptyList()
    @Volatile private var transportsAttached = false
    @Volatile private var presenceSince = Long.MAX_VALUE
    private var transportJob: Job? = null
    private var tickerJob: Job? = null

    init {
        restoreInvitations()
        val storedRooms = roomPrefs.all
        storedRooms.forEach { (id, record) ->
            if (!id.startsWith("room-")) return@forEach
            (record as? String)?.let { value ->
                val encoded = if (value.startsWith("v2:")) runCatching {
                    String(Base64.getDecoder().decode(value.removePrefix("v2:")), Charsets.UTF_8)
                }.getOrNull() else value
                encoded?.let { FieldCodec.decode(it, 2) }
            }?.let { (name, code) ->
                var room = ProtectedRoom.join(name, code)?.takeIf { it.id == id } ?: return@forEach
                for (field in RoomMetadataField.entries) {
                    val saved = storedRooms[roomMetadataKey(id, field)] as? String ?: continue
                    room = room.restoreMetadata(field, saved)
                }
                rooms[id] = room
            }
        }
        store.addPeer(self)
        if (store.messages.value.isEmpty()) addGenesisMessages()
        viewModelScope.launch { store.messages.collect { recompute() } }
        viewModelScope.launch { store.peers.collect { recompute() } }
        viewModelScope.launch { store.conversations.collect { recompute() } }
        viewModelScope.launch { store.counters.collect { recompute() } }
        viewModelScope.launch {
            var joined = settings.state.value.communityJoined
            settings.state.collect { preferences ->
                if (!preferences.messages) {
                    ChatNotifications.dismissMessages(application, (store.conversations.value.map { it.id } + rooms.keys).distinct())
                }
                if (joined != preferences.communityJoined) {
                    joined = preferences.communityJoined
                    if (!joined) ChatNotifications.dismiss(application, "general")
                    else {
                        lastHistoryRequestAtMs = 0L
                        historyRequestedFrom.clear()
                        requestHistory()
                    }
                }
                recompute()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            settings.state.collect { preferences ->
                relayCache.maintain(if (preferences.relay) relayLimitBytes(preferences.relayCacheMiB) else 0L, System.currentTimeMillis())
            }
        }
        recompute()
        // Миграция старых данных: входящие личные сообщения, сохранённые с id = мой ключ,
        // возвращаем настоящему автору, чтобы беседа отображала собеседника.
        viewModelScope.launch(Dispatchers.IO) {
            store.messages.value
                .filter { it.conversationId == self.publicKeyHex && !it.outgoing && it.authorKeyHex.isNotBlank() }
                .forEach { store.updateConversationId(it.id, it.authorKeyHex) }
        }
    }

    // ------------------------------------------------------------------
    // Транспорты
    // ------------------------------------------------------------------

    fun attachTransports(list: List<ChatTransport>) {
        val next = list.distinctBy { it.name }
        if (transports == next) return
        tickerJob?.cancel()
        tickerJob = null
        transportJob?.cancel()
        transports.forEach { old ->
            runCatching { old.stop() }
        }
        transports = next
        transportsAttached = transports.isNotEmpty()
        presenceSince = if (transportsAttached) System.currentTimeMillis() else Long.MAX_VALUE
        pollStartedAt = -60_000L
        if (transportsAttached) startTicker()
        connectedSince = SystemClock.elapsedRealtime()
        probes.clear()
        historyRequestedFrom.clear()
        pingReplies.clear()
        synchronized(keyLock) { keys.clear(); answeredChecks.clear() }
        statusById.clear()
        helloReplyAtMs.clear()
        transports.forEach { statusById[it.name] = TransportStatus(it.name, false, "Ожидание…") }

        transportJob = viewModelScope.launch {
            for (transport in transports) {
                launch {
                    runCatching { transport.start() }.onFailure {
                        updateStatus(TransportStatus(transport.name, false, "Ошибка запуска"))
                    }
                }
                launch {
                    runCatching {
                        transport.incoming.collect { handleIncoming(it) }
                    }
                }
                launch {
                    runCatching {
                        transport.status.flowOn(Dispatchers.IO).collect { updateStatus(it) }
                    }
                }
            }
            if (transports.isNotEmpty()) {
                launch(Dispatchers.IO) {
                    restoreRoutes()
                    resendInvitations()
                    flushPrivateOutbox(routeImproved = true)
                    delay(1_500)
                    sendHello()
                    sendProfile()
                    requestHistory()
                }
            }
        }
        recompute()
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = viewModelScope.launch(Dispatchers.IO) {
            var lastHelloAtMs = 0L
            var lastPingAt = -30_000L
            while (isActive) {
                val now = System.currentTimeMillis()
                if (transports.isNotEmpty() && now - lastHelloAtMs >= AutoConfig.HELLO_PERIOD_MS) {
                    lastHelloAtMs = now
                    sendHello()
                }
                if (transports.isNotEmpty() && now - lastHistoryRequestAtMs >= HISTORY_PERIOD_MS) {
                    requestHistory()
                }
                val monotonic = SystemClock.elapsedRealtime()
                if (transports.isNotEmpty() && monotonic - lastPingAt >= 20_000L) {
                    lastPingAt = monotonic
                    val peers = activePeers(now).filterNot { it.isSelf }.map { it.publicKeyHex }.sorted()
                    val preferences = settings.state.value
                    if (preferences.relay) relayCache.retry(peers.toSet(), relayLimitBytes(preferences.relayCacheMiB), now, monotonic)
                        .forEach { cached -> if (settings.state.value.relay) forwardTo(cached.toKeyHex, ForwardLeg.DELIVERY, cached) }
                    val targets = probes.select(peers, monotonic)
                    if (targets.isNotEmpty()) pollStartedAt = monotonic
                    targets.forEach { peer ->
                        signedFrame("PING", "", peer)?.let {
                            probes.start(peer, it.id, SystemClock.elapsedRealtime())
                            dispatchSigned(it)
                        }
                    }
                }
                requestKeyCheck(_activeConversationId.value)
                resendInvitations()
                flushPrivateOutbox()
                store.markStalePeers(now)
                recompute()
                delay(TICK_MS)
            }
        }
    }

    // ------------------------------------------------------------------
    // Профиль
    // ------------------------------------------------------------------

    fun updateProfile(displayName: String, statusText: String, avatarBase64: String) {
        val name = displayName.trim().take(40).ifBlank { "Пользователь" }
        val status = statusText.trim().take(120)
        val avatar = avatarBase64.take(MAX_AVATAR_BASE64)
        profile = profile.copy(
            displayName = name,
            statusText = status,
            avatarBase64 = avatar,
            version = maxOf(profile.version + 1, System.currentTimeMillis())
        )
        runCatching {
            profileFile.writeText(
                FieldCodec.encode(listOf(profile.displayName, profile.statusText, profile.avatarBase64, profile.version.toString())),
                Charsets.UTF_8
            )
        }
        store.addPeer(self.copy(
            displayName = profile.displayName,
            statusText = profile.statusText,
            avatarBase64 = profile.avatarBase64,
            profileVersion = profile.version
        ).also { /* self — val, поэтому обновление через копию ниже */ })
        recompute()
        profileSentAtMs.clear()
        sendProfile()
    }

    /** Импортирует аватар: уменьшает до 256 px и возвращает base64 JPEG. */
    fun importAvatar(uri: Uri): String = try {
        val context = getApplication<Application>()
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return ""
        val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
        val scale = 256f / maxOf(original.width, original.height)
        val bitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                original,
                (original.width * scale).roundToInt().coerceAtLeast(1),
                (original.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else original
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
        Base64.getEncoder().encodeToString(out.toByteArray())
    } catch (_: Throwable) {
        ""
    }

    private fun loadProfile(): ProfileData {
        val raw = runCatching { profileFile.readText(Charsets.UTF_8) }.getOrNull() ?: return ProfileData()
        val fields = FieldCodec.decode(raw, 4) ?: return ProfileData()
        return ProfileData(
            displayName = fields[0].take(40).ifBlank { "Пользователь" },
            statusText = fields[1].take(120),
            avatarBase64 = fields[2].take(MAX_AVATAR_BASE64),
            version = fields[3].toLongOrNull() ?: 0L
        )
    }

    private fun sendProfile(toKeyHex: String = "") {
        val snapshot = profile
        val attempt = SystemClock.elapsedRealtime()
        if (toKeyHex.isNotEmpty() && !allowPeerRequest(profileSentAtMs, toKeyHex, attempt, 45_000)) return
        viewModelScope.launch(Dispatchers.IO) {
            val avatar = compactProfileAvatar(snapshot.avatarBase64)
            val text = ChatContentCipher.seal(FieldCodec.encode(listOf(snapshot.displayName, snapshot.statusText, avatar, snapshot.version.toString())))
            val sent = signedFrame("PROFILE", text, toKeyHex)?.let { sendToAll(it) } == true
            if (!sent && toKeyHex.isNotEmpty()) profileSentAtMs.remove(toKeyHex, attempt)
        }
    }

    private var packedAvatar: Pair<String, String>? = null
    private fun compactProfileAvatar(source: String): String {
        if (source.length <= AutoConfig.PROFILE_WIRE_AVATAR) return source
        packedAvatar?.takeIf { it.first == source }?.let { return it.second }
        val compact = runCatching {
            val bytes = Base64.getDecoder().decode(source)
            if (MediaGuard.inspect(bytes)?.kind != AttachmentKind.IMAGE) return ""
            val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
            try { com.zdtd.chat.ui.encodeCompactAvatar(image) } finally { image.recycle() }
        }.getOrDefault("")
        packedAvatar = source to compact
        return compact
    }

    // ------------------------------------------------------------------
    // Отправка
    // ------------------------------------------------------------------

    fun sendText(text: String) {
        if (!settings.state.value.communityJoined) return
        val body = text.trim()
        if (ContactInvitation.PREFIX in body || ProtectedRoom.INVITE_PREFIX in body) return
        if (body.isEmpty() || body.length > AutoConfig.MAX_MESSAGE_CHARS) return
        val unsigned = signedFrame("MSG", ChatContentCipher.seal(body))
        val signed = unsigned ?: return
        val message = ChatMessage(
            id = signed.id,
            authorKeyHex = self.publicKeyHex,
            authorCryptoId = self.cryptoId,
            authorRole = self.role,
            text = body,
            timestampMs = signed.timestampMs,
            outgoing = true,
            delivery = if (transports.isEmpty()) "LOCAL" else "SENDING",
            wire = ChatProtocol.encode(signed)
        )
        store.addMessage(message)
        store.incrementSent()
        dispatchSigned(signed) { accepted ->
            store.updateDelivery(message.id, if (accepted) "SENT" else "FAILED")
            recompute()
        }
        recompute()
    }

    fun sendImage(uri: Uri, conversationId: String = "general") = sendAttachment(uri, AttachmentKind.IMAGE, conversationId)

    fun sendVideo(uri: Uri, conversationId: String = "general") = sendAttachment(uri, AttachmentKind.VIDEO, conversationId)

    fun sendFile(uri: Uri, conversationId: String = "general") = sendAttachment(uri, AttachmentKind.FILE, conversationId)

    fun dismissAttachmentNotice() {
        attachmentNotice = ""
        recompute()
    }

    private fun reportAttachmentNotice(text: String) {
        attachmentNotice = text
        recompute()
    }

    private fun sendAttachment(uri: Uri, requested: AttachmentKind, conversationId: String) {
        if (sendPolicy(conversationId) == null) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!attachmentSends.tryAcquire()) {
                reportAttachmentNotice("Дождитесь окончания отправки других вложений.")
                return@launch
            }
            try {
                prepareAndSendAttachment(uri, requested, conversationId)
            } finally {
                attachmentSends.release()
            }
        }
    }

    private suspend fun prepareAndSendAttachment(uri: Uri, requested: AttachmentKind, conversationId: String) {
        val cr = getApplication<Application>().contentResolver
        val name = MediaGuard.safeDisplayName(runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty())
        val declared = runCatching { cr.getType(uri) }.getOrNull().orEmpty()
        val bytes = runCatching { cr.openInputStream(uri)?.use { it.readBounded() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            reportAttachmentNotice("Не удалось прочитать файл или он больше 20 МБ.")
            return
        }
        val expected = requested.takeIf { it != AttachmentKind.FILE } ?: MediaGuard.declaredKind(declared, name)
        val media = if (expected == AttachmentKind.FILE) null else MediaGuard.inspect(bytes)
        if (expected != AttachmentKind.FILE && !MediaGuard.matchesDeclared(media, expected, declared, name)) {
            reportAttachmentNotice(MEDIA_WARNING)
            return
        }
        val policy = sendPolicy(conversationId) ?: return

        val id = ChatProtocol.newId()
        val kind = media?.kind ?: AttachmentKind.FILE
        val mime = media?.mime ?: "application/octet-stream"
        val localDir = File(attachmentsDir, id).apply { mkdirs() }
        val localFile = File(localDir, "payload")
        if (runCatching { localFile.writeBytes(bytes) }.isFailure) {
            localFile.delete()
            localDir.delete()
            reportAttachmentNotice("Не удалось сохранить вложение на устройстве.")
            return
        }

        val message = ChatMessage(
            id = "file-$id", authorKeyHex = self.publicKeyHex, authorCryptoId = self.cryptoId, authorRole = self.role,
            text = "", timestampMs = System.currentTimeMillis(), outgoing = true, delivery = "SENDING",
            conversationId = conversationId,
            attachment = ChatAttachment(
                id = id, name = name, mime = mime, sizeBytes = bytes.size.toLong(),
                chunksTotal = AttachmentWire.partCount(bytes.size), localPath = localFile.absolutePath, kind = kind,
            ),
        )
        if (!store.addMessage(message)) {
            localFile.delete()
            localDir.delete()
            reportAttachmentNotice("Не удалось сохранить сообщение с вложением.")
            return
        }
        store.incrementSent()
        sendStoredAttachment(message, bytes, policy)
    }

    private suspend fun sendStoredAttachment(message: ChatMessage, bytes: ByteArray, policy: SendPolicy) {
        val attachment = checkNotNull(message.attachment)
        val total = attachment.chunksTotal
        val conversation = message.conversationId
        val recipient = conversation.takeUnless { it == "general" }.orEmpty()
        var acceptedWhole = false
        var progress = 0
        var shownPercent = 0
        var singleFrame: ChatFrame? = null

        suspend fun sendParts(routes: List<ChatTransport>): Boolean {
            var working = routes
            for (index in 0 until total) {
                if (working.isEmpty() || sendPolicy(conversation) != policy) return false
                if (acceptedWhole && store.findMessage(message.id)?.delivery == "DELIVERED") return true
                val frame = singleFrame ?: signedFrame("FILE", policy.seal(AttachmentWire.encode(
                    attachment.id, attachment.name, attachment.mime, bytes, index, total)), recipient) ?: return false
                if (total == 1) singleFrame = frame
                // A broadcast needs coverage on every available transport. Never count a mix of
                // unrelated successful writes as one complete route.
                working = if (working.size == 1) working.filter { sendAttachmentFrame(it, frame) } else supervisorScope {
                    working.map { route -> async { route.takeIf { sendAttachmentFrame(route, frame) } } }.awaitAll().filterNotNull()
                }
                if (working.isEmpty()) return false
                progress = maxOf(progress, index + 1)
                val percent = progress * 100 / total
                if (percent > shownPercent) {
                    shownPercent = percent
                    store.updateAttachmentSend(message.id, progress)
                }
                if ((index + 1) % 8 == 0 && index + 1 < total && working.any { it.name == "YGG" || it.name == "LAN" }) delay(55)
            }
            return true
        }

        try {
            val routes = attachmentRoutes(recipient, total == 1)
            if (recipient.isEmpty()) {
                acceptedWhole = sendParts(routes)
            } else {
                var completeAttempts = 0
                for (route in routes) {
                    if (store.findMessage(message.id)?.delivery == "DELIVERED" || sendPolicy(conversation) != policy) break
                    if (!sendParts(listOf(route))) continue
                    acceptedWhole = true
                    store.updateAttachmentSend(message.id, total, "WAIT_ACK")
                    val confirmed = withTimeoutOrNull(2_500L) {
                        store.messages.first { messages -> messages.any { it.id == message.id && it.delivery == "DELIVERED" } }
                    } != null
                    // Old clients consume the same data but do not send a FILE receipt. Limit
                    // full replay to one alternate route; never turn a timeout into delivery.
                    if (confirmed || ++completeAttempts >= 2) break
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The local copy stays available in the bubble even if the transfer failed.
        } finally {
            store.updateAttachmentSend(message.id, progress, if (acceptedWhole) "SENT" else "FAILED")
        }
    }

    private suspend fun sendAttachmentFrame(transport: ChatTransport, frame: ChatFrame): Boolean = try {
        withTimeoutOrNull(5_000L) { transport.send(frame) } == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun attachmentRoutes(recipient: String, inline: Boolean): List<ChatTransport> {
        val available = transports.filter { statusById[it.name]?.available == true }
        if (recipient.isEmpty()) return available
        val peerRoute = probes.snapshot(SystemClock.elapsedRealtime())[recipient]?.transport
            ?: store.onlinePeers(System.currentTimeMillis()).firstOrNull { it.publicKeyHex == recipient }?.transport
        return available.map { route ->
            val direct = (route as? DirectAttachmentTransport)?.hasAttachmentRoute(recipient) == true
            val priority = when {
                route.name == "LAN" && peerRoute == "LAN" && inline -> 0
                direct -> 1
                route.name == "LAN" && peerRoute == "LAN" -> 2
                route.name == "MQTT" -> 3
                route.name == "YGG" -> 4
                route.name == "LAN" -> 6
                else -> 5
            }
            route to priority
        }.sortedBy { it.second }.map { it.first }
    }

    fun react(messageId: String, emoji: String) {
        val message = store.findMessage(messageId) ?: return
        val policy = sendPolicy(message.conversationId) ?: return
        val mine = message.reactions.firstOrNull { it.authorKeyHex == self.publicKeyHex && it.emoji == emoji }
        val effectiveEmoji = if (mine != null) "" else emoji
        store.addReaction(messageId, ChatReaction(effectiveEmoji, self.publicKeyHex), remove = mine != null)
        val peer = message.conversationId.takeUnless { it == "general" }.orEmpty()
        val inner = FieldCodec.encode(listOf(messageId, effectiveEmoji, if (mine != null) "1" else "0"))
        signedFrame("REACTION", policy.seal(inner), peer)?.let { dispatchSigned(it) }
        recompute()
    }

    // ------------------------------------------------------------------
    // Личные чаты и ключи
    // ------------------------------------------------------------------

    fun openConversation(id: String) {
        val safeId = id.lowercase().takeIf { it in rooms.keys || validPeerKey(it) } ?: "general"
        if (validPeerKey(safeId)) {
            val peer = store.peers.value.firstOrNull { it.publicKeyHex == safeId }
            store.ensureConversation(
                safeId,
                displayName = peer?.displayName.orEmpty(),
                cryptoId = peer?.cryptoId.orEmpty()
            )
        }
        _activeConversationId.value = safeId
        if (safeId != "general" || settings.state.value.communityJoined) {
            store.markConversationRead(safeId)
            ChatNotifications.dismiss(getApplication<Application>(), safeId)
        }
        requestKeyCheck(safeId)
        syncActiveRoomMetadata(safeId)
        recompute()
    }

    fun createRoom(name: String): String? {
        val normalized = ProtectedRoom.normalizeName(name) ?: return null
        return saveRoom(ProtectedRoom.create(normalized), publishName = true)
    }

    fun joinRoom(name: String, code: String): String? = ProtectedRoom.join(name, code)?.let { saveRoom(it) }

    private fun saveRoom(room: ProtectedRoom, publishName: Boolean = false): String? {
        synchronized(roomLock) {
            if (rooms.containsKey(room.id)) return room.id
            if (rooms.size >= 40) return null
            val record = Base64.getEncoder().encodeToString(FieldCodec.encode(listOf(room.localName, room.invite())).toByteArray(Charsets.UTF_8))
            val editor = roomPrefs.edit().putString(room.id, "v2:$record") // Keep the legacy key record readable.
            // A legacy client might have removed only the invite before an upgrade.
            for (field in RoomMetadataField.entries) editor.remove(roomMetadataKey(room.id, field))
            val name = if (publishName) {
                RoomMetadataChange.sign(room.id, RoomMetadataField.NAME, System.currentTimeMillis(),
                    self.publicKeyHex, room.name, signSeed) ?: return null
            } else null
            if (name != null) editor.putString(roomMetadataKey(room.id, name.field), room.saveMetadata(name))
            if (!editor.commit()) return null
            rooms[room.id] = if (name != null) room.withMetadata(name) else room
        }
        recompute()
        return room.id
    }

    fun roomInvite(id: String): String? = rooms[id]?.invite()

    /** Null leaves a field unchanged; an empty avatar removes it. */
    fun updateRoomMetadata(id: String, name: String?, avatar: String?): Boolean {
        val newName = name?.let { ProtectedRoom.normalizeName(it) ?: return false }
        val (room, changes) = synchronized(roomLock) {
            val old = rooms[id] ?: return false
            var updated = old
            val edits = ArrayList<RoomMetadataChange>(2)
            val now = System.currentTimeMillis()
            for ((field, value) in listOf(RoomMetadataField.NAME to newName, RoomMetadataField.AVATAR to avatar)) {
                if (value == null) continue
                val previous = old.metadata(field)
                // A fallback name is local; explicitly setting it publishes it for the first time.
                if (value == previous?.value || (previous == null && field == RoomMetadataField.AVATAR && value.isEmpty())) continue
                val stamp = maxOf(now, (previous?.revision?.timestampMs ?: 0L) + 1L)
                if (stamp !in 1L..now + AutoConfig.MAX_FUTURE_SKEW_MS) return false
                val change = RoomMetadataChange.sign(id, field, stamp, self.publicKeyHex, value, signSeed) ?: return false
                updated = updated.withMetadata(change)
                edits += change
            }
            if (edits.isEmpty()) return true
            val editor = roomPrefs.edit()
            for (change in edits) editor.putString(roomMetadataKey(id, change.field), old.saveMetadata(change))
            if (!editor.commit()) return false
            rooms[id] = updated
            updated to edits
        }
        for (change in changes) sendRoomMetadata(room, change)
        recompute()
        return true
    }

    private fun roomMetadataKey(id: String, field: RoomMetadataField) = "metadata:$id:${field.tag}"

    private fun syncActiveRoomMetadata(id: String) {
        roomMetadataSyncJob?.cancel()
        roomMetadataSyncJob = if (!rooms.containsKey(id)) null else viewModelScope.launch(Dispatchers.IO) {
            var first = true
            while (isActive) {
                val room = rooms[id] ?: break
                if (transports.isNotEmpty()) {
                    signedFrame("ROOM_MSG", room.sealMetadataQuery(self.publicKeyHex))?.let { sendToAll(it) }
                }
                // A quick retry helps a newly established overlay route, then poll only the open room.
                delay(if (first) 3_000L else 45_000L)
                first = false
            }
        }
    }

    private fun sendRoomMetadata(room: ProtectedRoom, change: RoomMetadataChange, to: String = "") {
        if (transports.isEmpty()) return
        signedFrame("ROOM_MSG", room.sealMetadataUpdate(self.publicKeyHex, to, change), to)?.let { dispatchSigned(it) }
    }

    private suspend fun handleRoomMetadata(frame: ChatFrame, sender: String, room: ProtectedRoom, payload: String, now: Long) {
        val packet = withContext(Dispatchers.Default) { room.openMetadata(sender, frame.toKeyHex, payload) } ?: return
        when (packet) {
            is RoomMetadataPacket.Query -> {
                if (frame.timestampMs !in now - 60_000L..now + 60_000L) return
                val current = rooms[room.id] ?: return
                val changes = listOf(RoomMetadataField.NAME to packet.name, RoomMetadataField.AVATAR to packet.avatar)
                    .mapNotNull { (field, known) -> current.metadata(field)?.takeIf { known == null || known < it.revision } }
                if (changes.isNotEmpty() && allowPeerRequest(roomMetadataReplies, room.id, SystemClock.elapsedRealtime(), 2_000L)) {
                    for (change in changes) sendRoomMetadata(current, change, sender)
                }
            }
            is RoomMetadataPacket.Update -> {
                val change = packet.change
                if (change.revision.timestampMs > now + AutoConfig.MAX_FUTURE_SKEW_MS) return
                val saved = withContext(Dispatchers.IO) {
                    synchronized(roomLock) {
                        val current = rooms[room.id] ?: return@synchronized false
                        val updated = current.withMetadata(change)
                        if (updated === current || !roomPrefs.edit().putString(roomMetadataKey(room.id, change.field),
                                current.saveMetadata(change)).commit()) return@synchronized false
                        rooms[room.id] = updated
                        true
                    }
                }
                if (saved) recompute()
            }
        }
    }

    fun leaveRoom(id: String): Boolean {
        synchronized(roomLock) {
            if (!rooms.containsKey(id)) return false
            val editor = roomPrefs.edit().remove(id)
            for (field in RoomMetadataField.entries) editor.remove(roomMetadataKey(id, field))
            if (!editor.commit()) return false
            rooms.remove(id)
        }
        closeConversation()
        return true
    }

    fun sendRoomText(id: String, text: String): Boolean {
        val room = rooms[id] ?: return false
        val body = text.trim()
        if (body.isEmpty() || body.length > AutoConfig.MAX_MESSAGE_CHARS || ProtectedRoom.INVITE_PREFIX in body || ContactInvitation.PREFIX in body) return false
        val frame = signedFrame("ROOM_MSG", room.seal(self.publicKeyHex, body)) ?: return false
        val hasTransport = transports.isNotEmpty()
        store.addMessage(ChatMessage(frame.id, self.publicKeyHex, self.cryptoId, self.role, body, frame.timestampMs,
            outgoing = true, delivery = if (hasTransport) "SENDING" else "LOCAL", conversationId = id))
        store.incrementSent()
        if (hasTransport) dispatchSigned(frame) { sent -> store.updateDelivery(frame.id, if (sent) "SENT" else "FAILED"); recompute() }
        recompute()
        return true
    }

    /** Возврат к списку чатов: активной снова становится общая беседа. */
    fun closeConversation() = openConversation("general")

    fun clearChat(id: String): Boolean = store.clearConversation(id).also { if (it) recompute() }

    fun removeMessageHere(id: String): Boolean = store.removeLocalMessage(id).also { if (it) recompute() }

    fun changeOwnMessage(id: String, text: String?): Boolean {
        val message = store.findMessage(id)?.takeIf { it.outgoing && it.authorKeyHex == self.publicKeyHex && !it.deleted } ?: return false
        if (message.conversationId == "general" && !settings.state.value.communityJoined) return false
        val replacement = text?.trim()
        if (replacement != null && (replacement.isEmpty() || replacement.length > AutoConfig.MAX_MESSAGE_CHARS ||
                ContactInvitation.PREFIX in replacement || ProtectedRoom.INVITE_PREFIX in replacement)) return false
        val room = rooms[message.conversationId]
        val recipient = message.conversationId.takeIf { validPeerKey(it) }.orEmpty()
        val raw = FieldCodec.encode(listOf("message-change-v1", id, replacement.orEmpty()))
        val sealed = when {
            room != null -> ConversationCipher.seal(raw, room.mutationKey())
            recipient.isNotEmpty() -> (sendPolicy(recipient) ?: return false).seal(raw)
            message.conversationId == "general" -> ChatContentCipher.seal(raw)
            else -> return false
        }
        val stamp = maxOf(System.currentTimeMillis(), message.timestampMs, message.revisionAt + 1)
        val frame = signedFrame(if (replacement == null) "MSG_DELETE" else "MSG_EDIT",
            FieldCodec.encode(listOf(room?.id.orEmpty(), sealed)), recipient, timestamp = stamp) ?: return false
        val wire = ChatProtocol.encode(frame)
        if (!store.changeMessage(id, self.publicKeyHex, message.conversationId, stamp, wire, replacement)) return false
        dispatchSigned(frame)
        // Redeliver once for a cold overlay. General and 1:1 revisions also go in history batches.
        viewModelScope.launch(Dispatchers.IO) {
            delay(650)
            if (store.findMessage(id)?.revisionWire == wire) sendToAll(frame)
        }
        recompute()
        return true
    }

    private fun handleMutation(frame: ChatFrame, author: String) {
        val (roomId, encrypted) = FieldCodec.decode(frame.text, 2) ?: return
        if (roomId.isNotEmpty() && frame.toKeyHex.isNotEmpty()) return
        val chat = roomId.ifEmpty { if (frame.toKeyHex.isEmpty()) "general" else author }
        if (chat == "general" && !settings.state.value.communityJoined) return
        val clean = if (roomId.isEmpty()) openIncomingPayload(frame.copy(text = encrypted), author)
            else rooms[roomId]?.let { ConversationCipher.open(encrypted, it.mutationKey()) }
        val (domain, id, text) = clean?.let { FieldCodec.decode(it, 3) } ?: return
        if (domain != "message-change-v1" || id.isBlank() || id.length > 128) return
        val edit = frame.type == "MSG_EDIT"
        if ((edit && (text.isBlank() || text.length > AutoConfig.MAX_MESSAGE_CHARS)) || (!edit && text.isNotEmpty())) return
        val change = Mutation(id, chat, author, frame, text.takeIf { edit })
        if (store.findMessage(id) != null) applyMutation(change)
        else synchronized(earlyMutations) {
            val index = Triple(id, chat, author)
            val old = earlyMutations[index]
            if (old == null || (old.text != null && old.frame.timestampMs <= frame.timestampMs)) {
                if (earlyMutations.size >= 96 && old == null) earlyMutations.remove(earlyMutations.keys.first())
                earlyMutations[index] = change
            }
        }
    }

    private fun applyMutation(change: Mutation) {
        store.changeMessage(change.id, change.author, change.chat, change.frame.timestampMs, ChatProtocol.encode(change.frame), change.text)
    }

    private fun applyEarlyMutation(message: ChatMessage) {
        synchronized(earlyMutations) { earlyMutations.remove(Triple(message.id, message.conversationId, message.authorKeyHex)) }
            ?.let(::applyMutation)
    }

    fun sendPrivateText(peerKeyHex: String, text: String): Boolean {
        if (!validPeerKey(peerKeyHex)) return false
        val body = text.trim()
        if (ContactInvitation.PREFIX in body || ProtectedRoom.INVITE_PREFIX in body) return false
        if (body.isEmpty() || body.length > AutoConfig.MAX_MESSAGE_CHARS) return false
        val policy = synchronized(keyLock) {
            val stored = storedKey(peerKeyHex)
            val status = security(peerKeyHex)
            if (status != ConversationSecurity.NO_KEY && status != ConversationSecurity.VERIFIED && status != ConversationSecurity.WAITING) return false
            SendPolicy(stored?.bytes)
        }
        val payload = FieldCodec.encode(listOf(self.publicKeyHex, body))
        val frame = signedFrame("MSG", policy.seal(payload), peerKeyHex) ?: return false
        val message = ChatMessage(
            id = frame.id,
            authorKeyHex = self.publicKeyHex,
            authorCryptoId = self.cryptoId,
            authorRole = self.role,
            text = body,
            timestampMs = frame.timestampMs,
            outgoing = true,
            delivery = PrivateOutbox.QUEUED,
            conversationId = peerKeyHex,
            wire = ChatProtocol.encode(frame)
        )
        if (!store.addMessage(message)) return false
        store.incrementSent()
        flushPrivateOutbox(peerKeyHex)
        recompute()
        return true
    }

    private fun flushPrivateOutbox(peer: String? = null, routeImproved: Boolean = false) {
        if (transports.isEmpty()) return
        val all = store.messages.value.filter { it.authorKeyHex == self.publicKeyHex && PrivateOutbox.pending(it) }
        if (peer == null) outbox.retain(all.mapTo(HashSet()) { it.id })
        if (all.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val online = store.onlinePeers(wall).mapTo(HashSet()) { it.publicKeyHex }
        for (msg in all) {
            val dest = msg.conversationId
            if (peer != null && dest != peer) continue
            if (wall - msg.timestampMs > AutoConfig.MAX_PAST_SKEW_MS) { store.updateDelivery(msg.id, "EXPIRED"); continue }
            val policy = sendPolicy(dest)
            if (policy == null) { if (dest in online || peer == dest) requestKeyCheck(dest); continue }
            // A recent proof is itself evidence of reachability, even before HELLO has arrived.
            if (dest !in online && policy.key == null) continue
            if (!outbox.claim(msg.id, now, routeImproved)) continue
            val frame = ChatProtocol.decode(msg.wire, AutoConfig.ROOM_ID)
            if (frame == null || frame.type != "MSG" || frame.toKeyHex != dest || frame.id != msg.id || frame.fromKeyHex != self.publicKeyHex) {
                store.updateDelivery(msg.id, "FAILED")
                continue
            }
            val opened = if (policy.key != null) ConversationCipher.open(frame.text, policy.key) else ChatContentCipher.open(frame.text)
            if (opened == null) { store.updateDelivery(msg.id, "KEY_CHANGED"); continue }
            dispatchSigned(frame) { accepted ->
                store.updateDelivery(msg.id, if (accepted) PrivateOutbox.WAIT_ACK else PrivateOutbox.QUEUED)
                recompute()
            }
            if (policy.key != null) {
                transportJob?.let { parent ->
                    viewModelScope.launch(parent + Dispatchers.IO) {
                        delay(1_200)
                        if (store.findMessage(msg.id)?.let(PrivateOutbox::pending) == true &&
                            sendPolicy(dest)?.key?.contentEquals(policy.key) == true) tryViaPeers(frame)
                    }
                }
            }
        }
    }

    /** Возвращает готовый ключ для передачи собеседнику; сохраняет его в этом диалоге. */
    fun shareConversationKey(peerKeyHex: String): String? {
        if (!validPeerKey(peerKeyHex)) return null
        val key = synchronized(keyLock) {
            val existing = storedKey(peerKeyHex)
            if (existing != null) existing.bytes else ConversationCipher.generateKey().takeIf { persistKey(peerKeyHex, it) }
        } ?: return null
        store.ensureConversation(peerKeyHex)
        requestKeyCheck(peerKeyHex)
        recompute()
        return ConversationCipher.exportKey(key)
    }

    /** Импорт ключа, полученного от собеседника. false — строка не прошла проверку. */
    fun setConversationKey(peerKeyHex: String, keyBase64: String): Boolean {
        if (!validPeerKey(peerKeyHex)) return false
        val key = ConversationCipher.importKey(keyBase64) ?: return false
        val saved = synchronized(keyLock) {
            val old = storedKey(peerKeyHex)?.bytes
            val ok = (old != null && old.contentEquals(key)) || persistKey(peerKeyHex, key)
            if (ok) {
                pendingInvites.remove(peerKeyHex)
                pairing.edit().remove("pending:$peerKeyHex").remove("provisional:$peerKeyHex").apply()
            }
            ok
        }
        if (!saved) return false
        store.ensureConversation(peerKeyHex)
        requestKeyCheck(peerKeyHex)
        recompute()
        return true
    }

    private fun validPeerKey(peer: String): Boolean = peer.length == 64 && peer != self.publicKeyHex &&
        peer.all { it in '0'..'9' || it in 'a'..'f' }

    fun issueContactCode(): String {
        val (invite, code) = ContactInvitation.issue(self.publicKeyHex, profile.displayName, signSeed, System.currentTimeMillis(), localOverlayNode())
        synchronized(keyLock) {
            val editor = pairing.edit()
            issuedInvites.entries.removeAll { (id, offer) ->
                (offer.invite.expiry <= System.currentTimeMillis()).also { if (it) editor.remove("offer:$id") }
            }
            if (issuedInvites.size >= 4) issuedInvites.keys.first().let { id -> issuedInvites.remove(id); editor.remove("offer:$id") }
            if (!editor.putString("offer:${invite.id}", "$code|").commit()) return ""
            issuedInvites[invite.id] = IssuedInvite(invite, code)
        }
        return code
    }

    private fun restoreInvitations() {
        val now = System.currentTimeMillis()
        val cleanup = pairing.edit()
        for ((slot, value) in pairing.all) {
            if (value !is String) continue
            when {
                slot.startsWith("offer:") -> {
                    val fields = value.split('|', limit = 2).takeIf { it.size == 2 }
                    val invite = fields?.let { ContactInvitation.parse(it[0], now) }
                    if (invite != null && invite.owner == self.publicKeyHex && slot == "offer:${invite.id}") {
                        issuedInvites[invite.id] = IssuedInvite(invite, fields[0], fields[1].ifBlank { null })
                    } else cleanup.remove(slot)
                }
                slot.startsWith("pending:") -> {
                    val invite = ContactInvitation.parse(value, now)
                    if (invite != null && slot == "pending:${invite.owner}" && validPeerKey(invite.owner)) {
                        pendingInvites[invite.owner] = PendingInvite(invite)
                    } else cleanup.remove(slot)
                }
            }
        }
        cleanup.apply()
    }

    // Only QR-derived keys that have never passed confirmation may compete. In a crossed
    // exchange both phones choose the same (owner,id), irrespective of packet/scan order.
    // Bind provenance to the actual key on disk, including across interrupted writes.
    private fun selectInvite(peer: String, invite: ContactInvitation, recipient: String, replace: Boolean = false): Boolean {
        val candidate = invite.keyFor(recipient)
        val old = storedKey(peer)
        if (old?.bytes?.contentEquals(candidate) == true) return true
        val priority = invite.owner + invite.id
        if (old != null && !replace) {
            val bytes = old.bytes ?: return false
            val fields = pairing.getString("provisional:$peer", null)?.split('|')?.takeIf { it.size == 3 } ?: return false
            if (fields[1] != keyTag(bytes) || pairing.getString("confirmed:$peer", null) == keyTag(bytes) ||
                old.sync?.status(SystemClock.elapsedRealtime()) == ConversationSecurity.VERIFIED) return false
            if (fields[0] < priority && (fields[2].toLongOrNull() ?: 0L) >= System.currentTimeMillis()) return true
        }
        if (!persistKey(peer, candidate)) return false
        return pairing.edit().putString("provisional:$peer", "$priority|${keyTag(candidate)}|${invite.expiry}").commit()
    }

    private fun keyTag(bytes: ByteArray) = AutoConfig.sha256Hex(ConversationCipher.exportKey(bytes))

    fun acceptContactCode(code: String): String? {
        return importContactCode(code, replace = false)
    }

    fun repairContactCode(code: String): String? = importContactCode(code, replace = true)

    private fun importContactCode(code: String, replace: Boolean): String? {
        val invite = ContactInvitation.parse(code.trim(), System.currentTimeMillis()) ?: return null
        if (!validPeerKey(invite.owner)) return null
        val added = synchronized(keyLock) {
            if (pendingInvites.size >= 8 && invite.owner !in pendingInvites) return@synchronized false
            if (!selectInvite(invite.owner, invite, self.publicKeyHex, replace)) return@synchronized false
            if (!pairing.edit().putString("pending:${invite.owner}", code.trim()).commit()) return@synchronized false
            pendingInvites[invite.owner] = PendingInvite(invite)
            true
        }
        if (!added) return null
        store.ensureConversation(invite.owner, displayName = invite.name, cryptoId = AutoConfig.cryptoIdFor(invite.owner))
        resendInvitations()
        recompute()
        return invite.owner
    }

    private fun resendInvitations() {
        if (transports.isEmpty()) return
        val todo = synchronized(keyLock) {
            val now = SystemClock.elapsedRealtime()
            pendingInvites.entries.removeAll { (peer, pending) ->
                (pending.invite.expiry <= System.currentTimeMillis() ||
                    keys[peer]?.sync?.status(now) == ConversationSecurity.VERIFIED).also { if (it) pairing.edit().remove("pending:$peer").apply() }
            }
            pendingInvites.values.filter { pending ->
                (pending.lastSent?.let { now - it >= 10_000L } ?: true).also { if (it) pending.lastSent = now }
            }.map { it.invite }
        }
        for (invite in todo) {
            // Only a user-accepted invitation reaches this path. Reapply its signed route after a restart.
            val targetNode = invite.overlayNode
            if (targetNode != null) learnOverlayRoute(invite.owner, targetNode, invite.issuedAt)
            val returnNode = if (targetNode != null) localOverlayNode() else null
            val fields = FieldCodec.encode(listOfNotNull(invite.id, invite.acceptance(self.publicKeyHex), returnNode))
            signedFrame(ContactInvitation.ACCEPT, fields, invite.owner)?.let { frame ->
                dispatchSigned(frame) { requestKeyCheck(invite.owner, eager = true) }
            }
        }
    }

    private fun handleContactAcceptance(frame: ChatFrame, peer: String) {
        val fields = FieldCodec.decode(frame.text, 3) ?: FieldCodec.decode(frame.text, 2) ?: return
        val (id, proof) = fields
        val returnNode = fields.getOrNull(2)
        if (returnNode != null && !CommunityRoutes.nodeKey(returnNode)) return
        val accepted = synchronized(keyLock) {
            val offer = issuedInvites[id] ?: return
            if (returnNode != null && offer.invite.overlayNode == null) return
            if (offer.invite.expiry <= System.currentTimeMillis() || (offer.recipient != null && offer.recipient != peer) ||
                !offer.invite.accepts(peer, proof)) return
            if (offer.recipient == null) {
                if (!pairing.edit().putString("offer:$id", "${offer.code}|$peer").commit()) return
                offer.recipient = peer
            }
            // Both the outer signature (verified at ingress) and the offer proof have passed.
            if (returnNode != null) learnOverlayRoute(peer, returnNode, frame.timestampMs)
            if (!selectInvite(peer, offer.invite, peer)) {
                if (repairOffer == null && refusedOffer != (id to peer)) repairOffer = id to peer
                return@synchronized false
            }
            true
        }
        if (accepted) {
            store.ensureConversation(peer, cryptoId = AutoConfig.cryptoIdFor(peer))
            requestKeyCheck(peer, eager = true)
            sendProfile(peer)
        }
        recompute()
    }

    fun resolveContactRepair(peer: String, allow: Boolean) {
        val changed = synchronized(keyLock) {
            val request = repairOffer?.takeIf { it.second == peer } ?: return
            val offer = issuedInvites[request.first]
            repairOffer = null
            if (!allow) refusedOffer = request
            allow && offer?.recipient == peer && offer.invite.expiry > System.currentTimeMillis() &&
                selectInvite(peer, offer.invite, peer, replace = true)
        }
        if (changed) { store.ensureConversation(peer); requestKeyCheck(peer, eager = true) }
        recompute()
    }

    // Вызывать под keyLock: запись ключа и замена состояния проверки не разделяются.
    private fun storedKey(peer: String): StoredKey? {
        if (keys.containsKey(peer)) return keys[peer]
        val file = File(keysDir, "$peer.key")
        val loaded = try {
            StoredKey(AtomicFile(file).openRead().bufferedReader().use { reader ->
                val chars = CharArray(128)
                val count = reader.read(chars)
                if (count <= 0 || reader.read() != -1) null else ConversationCipher.importKey(String(chars, 0, count))
            })
        } catch (_: java.io.FileNotFoundException) {
            if (file.exists() || File(keysDir, "$peer.key.bak").exists()) StoredKey(null) else null
        } catch (_: java.io.IOException) {
            StoredKey(null)
        }
        keys[peer] = loaded
        return loaded
    }

    private fun persistKey(peer: String, key: ByteArray): Boolean = runCatching {
        val file = AtomicFile(File(keysDir, "$peer.key"))
        val output = file.startWrite()
        try {
            output.write(ConversationCipher.exportKey(key).toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        // AtomicFile.finishWrite не сообщает об ошибке переименования; сверяем то, что читается с диска.
        val persisted = file.openRead().bufferedReader().use { ConversationCipher.importKey(it.readText()) }
        if (persisted == null || !persisted.contentEquals(key)) return@runCatching false
        keys[peer] = StoredKey(key)
        answeredChecks.remove(peer)
        true
    }.getOrDefault(false)

    private fun security(peer: String): ConversationSecurity = synchronized(keyLock) {
        if (!validPeerKey(peer)) return@synchronized ConversationSecurity.NO_KEY
        val stored = storedKey(peer) ?: return@synchronized ConversationSecurity.NO_KEY
        stored.sync?.status(SystemClock.elapsedRealtime()) ?: ConversationSecurity.LOCAL_KEY_ERROR
    }

    private fun sendPolicy(peer: String): SendPolicy? = synchronized(keyLock) {
        if (peer == "general") return@synchronized if (settings.state.value.communityJoined) SendPolicy(null) else null
        if (!validPeerKey(peer)) return@synchronized null
        val stored = storedKey(peer) ?: return@synchronized SendPolicy(null)
        if (stored.sync?.status(SystemClock.elapsedRealtime()) == ConversationSecurity.VERIFIED) SendPolicy(stored.bytes) else null
    }

    private fun openIncomingPayload(frame: ChatFrame, peer: String): String? {
        if (frame.toKeyHex.isEmpty()) return ChatContentCipher.open(frame.text) ?: frame.text
        val stored = synchronized(keyLock) { storedKey(peer) }
        // После настройки ключа никакого отката на общий ключ и тем более на сырой текст.
        return if (stored == null) ChatContentCipher.open(frame.text)
        else stored.bytes?.let { ConversationCipher.open(frame.text, it) }
    }

    private fun requestKeyCheck(peer: String, eager: Boolean = false) {
        if (!validPeerKey(peer) || transports.isEmpty()) return
        val token = synchronized(keyLock) { storedKey(peer)?.sync?.poll(SystemClock.elapsedRealtime(), eager) } ?: return
        signedFrame(ConversationKeySync.QUERY, token, peer)?.let { frame ->
            dispatchSigned(frame)
            if (security(peer) == ConversationSecurity.WAITING) tryViaPeers(frame)
        }
    }

    private fun handleKeyCheck(frame: ChatFrame, peer: String, viaRelay: String? = null) {
        val now = SystemClock.elapsedRealtime()
        if (frame.type == ConversationKeySync.QUERY) {
            val token = frame.text.takeIf(ConversationKeySync::validNonce) ?: return
            val proof = synchronized(keyLock) {
                if (answeredChecks[peer]?.let { now - it < 1_000 } == true) return
                if (answeredChecks.size >= 256 && peer !in answeredChecks) answeredChecks.remove(answeredChecks.keys.first())
                answeredChecks[peer] = now
                // Не кэшируем отсутствие ключа при незапрошенном опросе от незнакомца.
                val stored = if (peer in keys || File(keysDir, "$peer.key").exists()) storedKey(peer) else null
                stored?.bytes?.let { ConversationKeySync.makeProof(it, frame.room, token, peer, self.publicKeyHex) }
                    ?: ConversationKeySync.NO_KEY
            }
            signedFrame(ConversationKeySync.REPLY, FieldCodec.encode(listOf(token, proof)), peer)?.let { answer ->
                dispatchSigned(answer)
                if (viaRelay != null) forwardTo(viaRelay, ForwardLeg.RECEIPT, answer)
            }
            if (proof != ConversationKeySync.NO_KEY) requestKeyCheck(peer, eager = true)
        } else {
            val (token, proof) = FieldCodec.decode(frame.text, 2) ?: return
            val accepted = synchronized(keyLock) {
                val stored = keys[peer]
                val ok = stored?.sync?.accept(now, token, proof, frame.room, self.publicKeyHex, peer) == true
                if (ok && stored?.sync?.status(now) == ConversationSecurity.VERIFIED) {
                    if (pairing.contains("provisional:$peer") || pairing.getString("confirmed:$peer", null) != keyTag(stored.bytes!!)) {
                        pairing.edit().remove("provisional:$peer").putString("confirmed:$peer", keyTag(stored.bytes!!)).apply()
                    }
                }
                ok
            }
            if (accepted) { recompute(); flushPrivateOutbox(peer, routeImproved = true) }
        }
    }

    private fun signedFrame(type: String, text: String, toKeyHex: String = "", timestamp: Long = System.currentTimeMillis()): ChatFrame? = runCatching {
        ChatProtocol.sign(
            ChatFrame(
                type = type,
                room = AutoConfig.ROOM_ID,
                id = ChatProtocol.newId(),
                fromKeyHex = self.publicKeyHex,
                toKeyHex = toKeyHex,
                text = text,
                timestampMs = timestamp,
                signature = ""
            ),
            signSeed
        )
    }.getOrNull()

    private fun sendHello(toKeyHex: String = "") {
        signedFrame("HELLO", localOverlayNode().orEmpty(), toKeyHex)?.let { dispatchSigned(it) }
    }

    private fun localOverlayNode(): String? = transports.filterIsInstance<OverlayDiscovery>()
        .firstNotNullOfOrNull { it.localNodeKey()?.takeIf(CommunityRoutes::nodeKey) }

    private fun learnOverlayRoute(peer: String, node: String, seenAt: Long) {
        transports.filterIsInstance<OverlayDiscovery>().forEach { it.learnNode(peer, node, seenAt) }
    }

    private fun restoreRoutes() {
        val now = System.currentTimeMillis()
        val overlays = transports.filterIsInstance<OverlayDiscovery>()
        if (overlays.isEmpty()) return
        for ((author, value) in savedRoutes.all) {
            val hello = (value as? String)?.let { runCatching { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }.getOrNull() }
                ?.let { ChatProtocol.decode(it, AutoConfig.ROOM_ID) }
            if (hello == null || hello.type != "HELLO" || hello.toKeyHex.isNotEmpty() || hello.fromKeyHex != author ||
                !CommunityRoutes.nodeKey(hello.text) || hello.timestampMs !in now - CommunityRoutes.RECONNECT_TTL..now + 30_000 || !ChatProtocol.verify(hello)) {
                savedRoutes.edit().remove(author).apply()
                continue
            }
            overlays.forEach { it.learnNode(author, hello.text, hello.timestampMs) }
        }
    }

    private val routeWrites = ConcurrentHashMap<String, Long>()
    private fun saveRoute(hello: ChatFrame, now: Long) {
        if (!allowPeerRequest(routeWrites, hello.fromKeyHex, now, 60 * 60_000L)) return
        val all = savedRoutes.all
        val editor = savedRoutes.edit()
        if (hello.fromKeyHex !in all && all.size >= 32) editor.remove(all.keys.first())
        editor.putString(hello.fromKeyHex, Base64.getEncoder().encodeToString(ChatProtocol.encode(hello).toByteArray(Charsets.UTF_8))).apply()
    }

    private fun sendAck(messageId: String, toKeyHex: String, viaRelay: String? = null) {
        val frame = signedFrame("ACK", messageId, toKeyHex) ?: return
        dispatchSigned(frame)
        if (viaRelay != null) forwardTo(viaRelay, ForwardLeg.RECEIPT, frame)
    }

    private fun tryViaPeers(inner: ChatFrame) {
        if (transports.isEmpty() || inner.toKeyHex.isEmpty()) return
        store.onlinePeers(System.currentTimeMillis()).asSequence()
            .filter { !it.isSelf && it.publicKeyHex != inner.toKeyHex && validPeerKey(it.publicKeyHex) }
            .sortedByDescending { it.lastSeenAtMs }.take(2)
            .forEach { forwardTo(it.publicKeyHex, ForwardLeg.REQUEST, inner) }
    }

    private fun forwardTo(peer: String, leg: ForwardLeg, original: ChatFrame) {
        val body = ForwardedFrame(leg, original).encode()
        if (body.length > AutoConfig.maxTextChars(ForwardedFrame.TYPE)) return
        signedFrame(ForwardedFrame.TYPE, body, peer)?.let { dispatchSigned(it) }
    }

    private suspend fun handleForwarded(incoming: IncomingFrame) {
        val outer = incoming.frame
        if (outer.toKeyHex != self.publicKeyHex) return
        val forwarded = withContext(Dispatchers.Default) { ForwardedFrame.decode(outer, System.currentTimeMillis()) } ?: return
        val clock = SystemClock.elapsedRealtime()
        when (forwarded.leg) {
            ForwardLeg.REQUEST -> if (settings.state.value.relay && store.peers.value.any { it.publicKeyHex == outer.fromKeyHex } &&
                forwarding.allowRequest(forwarded, clock)) {
                if (forwarded.inner.type == "MSG") withContext(Dispatchers.IO) {
                    val preferences = settings.state.value
                    if (preferences.relay) relayCache.enqueueValidated(forwarded.inner, relayLimitBytes(preferences.relayCacheMiB), System.currentTimeMillis())
                }
                if (settings.state.value.relay) forwardTo(forwarded.inner.toKeyHex, ForwardLeg.DELIVERY, forwarded.inner)
            }
            ForwardLeg.RECEIPT -> if (settings.state.value.relay) {
                val traced = forwarding.acceptReceipt(forwarded, clock)
                val cached = if (forwarded.inner.type == "ACK") withContext(Dispatchers.IO) { relayCache.acknowledgeValidated(forwarded.inner) } else false
                if ((traced || cached) && settings.state.value.relay) forwardTo(forwarded.inner.toKeyHex, ForwardLeg.RETURN, forwarded.inner)
            }
            ForwardLeg.DELIVERY, ForwardLeg.RETURN -> handleIncoming(IncomingFrame(forwarded.inner, "P2P"),
                viaRelay = if (forwarded.leg == ForwardLeg.DELIVERY) outer.fromKeyHex else null)
        }
    }

    private fun dispatchSigned(frame: ChatFrame, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) { onResult(sendToAll(frame)) }
    }

    private suspend fun sendToAll(frame: ChatFrame): Boolean = supervisorScope {
        transports.map { transport -> async {
            try { transport.send(frame) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
        } }.awaitAll().any { it }
    }

    // ------------------------------------------------------------------
    // История: запрос, ответ, голосование по hash подписанного кадра
    // ------------------------------------------------------------------

    private fun requestHistory(toKeyHex: String = "") {
        if (toKeyHex.isEmpty() && !settings.state.value.communityJoined) return
        val now = System.currentTimeMillis()
        if (toKeyHex.isEmpty()) {
            if (now - lastHistoryRequestAtMs < HISTORY_PERIOD_MS) return
            lastHistoryRequestAtMs = now
        } else if (!allowPeerRequest(historyRequestedFrom, toKeyHex, now, HISTORY_PERIOD_MS)) return
        val requestId = ChatProtocol.newId()
        val frame = signedFrame(
            "HISTORY_REQ",
            ChatContentCipher.seal(
                FieldCodec.encode(listOf(requestId, (now - HISTORY_WINDOW_MS).toString(), HISTORY_LIMIT.toString()))
            )
        )?.copy(toKeyHex = toKeyHex) ?: return
        val signed = runCatching { ChatProtocol.sign(frame, signSeed) }.getOrNull() ?: return
        dispatchSigned(signed)
    }

    private fun respondHistory(requestId: String, sinceMs: Long, toKeyHex: String) {
        val now = System.currentTimeMillis()
        if (!allowPeerRequest(historyRespondedAtMs, toKeyHex, now, HISTORY_RESPOND_COOLDOWN_MS)) return
        val wires = store.framesForHistory(sinceMs, HISTORY_LIMIT, toKeyHex, includeGeneral = settings.state.value.communityJoined)
        if (wires.isEmpty()) return
        val batches = ArrayList<List<String>>()
        var batch = ArrayList<String>()
        var bytes = 0
        for (wire in wires) {
            if (wire.length > HISTORY_BATCH_WIRE_BYTES) continue // wire состоит только из ASCII
            if (batch.size >= HISTORY_BATCH_SIZE || bytes + wire.length + 1 > HISTORY_BATCH_WIRE_BYTES) {
                if (batch.isNotEmpty()) batches += batch
                batch = ArrayList()
                bytes = 0
            }
            batch += wire
            bytes += wire.length + 1
        }
        if (batch.isNotEmpty()) batches += batch
        for ((index, batch) in batches.withIndex()) {
            val payload = Base64.getEncoder().encodeToString(batch.joinToString("\n").toByteArray(Charsets.UTF_8))
            val frame = signedFrame(
                "HISTORY",
                ChatContentCipher.seal(
                    FieldCodec.encode(listOf(requestId, index.toString(), batches.size.toString(), payload))
                )
            )?.copy(toKeyHex = toKeyHex) ?: continue
            val signed = runCatching { ChatProtocol.sign(frame, signSeed) }.getOrNull() ?: continue
            dispatchSigned(signed)
        }
    }

    private fun allowPeerRequest(limits: ConcurrentHashMap<String, Long>, peer: String, now: Long, interval: Long): Boolean = synchronized(limits) {
        if (limits[peer]?.let { now - it < interval } == true) return@synchronized false
        if (limits.size >= 512) {
            limits.entries.removeIf { now - it.value >= interval }
            if (limits.size >= 512 && !limits.containsKey(peer)) return@synchronized false
        }
        limits[peer] = now
        true
    }

    private fun processHistoryBatch(fromKeyHex: String, text: String) {
        val fields = FieldCodec.decode(ChatContentCipher.open(text) ?: text, 4) ?: return
        val batchIndex = fields[1].toIntOrNull() ?: return
        val batchTotal = fields[2].toIntOrNull() ?: return
        if (batchTotal <= 0 || batchIndex !in 0 until batchTotal) return
        val raw = runCatching {
            String(Base64.getDecoder().decode(fields[3]), Charsets.UTF_8)
        }.getOrNull() ?: return
        for (wire in raw.lines()) {
            if (wire.isBlank() || wire.length > AutoConfig.MAX_FRAME_BYTES) continue
            val frame = ChatProtocol.decode(wire, AutoConfig.ROOM_ID) ?: continue
            if (!runCatching { ChatProtocol.verify(frame) }.getOrDefault(false)) continue
            // История от самого себя не должна превращаться в «входящее от собеседника».
            if (frame.fromKeyHex.equals(self.publicKeyHex, ignoreCase = true)) continue
            val now = System.currentTimeMillis()
            if (frame.timestampMs > now + AutoConfig.MAX_FUTURE_SKEW_MS ||
                frame.timestampMs < now - AutoConfig.MAX_PAST_SKEW_MS
            ) continue
            if (frame.toKeyHex.isNotEmpty() && !frame.toKeyHex.equals(self.publicKeyHex, ignoreCase = true)) continue
            val isPrivate = frame.toKeyHex.isNotEmpty()
            val author = frame.fromKeyHex.lowercase()
            if (!isPrivate && !settings.state.value.communityJoined) continue
            // Личную историю может дослать только её первоначальный отправитель.
            if (isPrivate && author != fromKeyHex) continue
            if (frame.type == "MSG_EDIT" || frame.type == "MSG_DELETE") { handleMutation(frame, author); continue }
            if (frame.type != "MSG") continue
            val opened = openIncomingPayload(frame, author) ?: continue
            val plaintext = if (isPrivate) privateMessageBody(opened, author) ?: continue else opened
            if (plaintext.length > AutoConfig.MAX_MESSAGE_CHARS) continue
            val hash = AutoConfig.sha256Hex(wire)
            val byHash = historyVotes.computeIfAbsent(frame.id) { ConcurrentHashMap() }
            byHash.computeIfAbsent(hash) { Collections.newSetFromMap(ConcurrentHashMap()) }.add(fromKeyHex)
            val local = store.findMessage(frame.id)
            if (local != null) {
                // Разные версии одного id: пока не наберём большинство, локальный текст не трогаем.
                if (local.wire == wire || local.wire.isEmpty()) continue
                if (isPrivate || byHash[hash].orEmpty().size < 2) continue
            }
            if (isPrivate) {
                store.ensureConversation(
                    author,
                    cryptoId = AutoConfig.cryptoIdFor(author)
                )
            }
            val message = ChatMessage(
                id = frame.id,
                authorKeyHex = frame.fromKeyHex,
                authorCryptoId = AutoConfig.cryptoIdFor(frame.fromKeyHex),
                authorRole = AutoConfig.roleFor(frame.fromKeyHex),
                text = plaintext,
                timestampMs = frame.timestampMs,
                outgoing = false,
                delivery = "SYNCED",
                conversationId = if (isPrivate) author else "general",
                wire = wire
            )
            if (store.addMessage(message)) applyEarlyMutation(message)
        }
        recompute()
    }

    // ------------------------------------------------------------------
    // Приём кадров
    // ------------------------------------------------------------------

    private suspend fun handleIncoming(incoming: IncomingFrame, viaRelay: String? = null) {
        val frame = incoming.frame
        if (frame.type == ContactInvitation.QR) return // код предназначен только для обмена вне транспорта
        if (frame.room != AutoConfig.ROOM_ID) return
        if (frame.toKeyHex.isNotEmpty() && !frame.toKeyHex.equals(self.publicKeyHex, ignoreCase = true)) return
        if (!withContext(Dispatchers.Default) { ChatProtocol.verify(frame) }) return

        val nowCheck = System.currentTimeMillis()
        if (frame.timestampMs > nowCheck + AutoConfig.MAX_FUTURE_SKEW_MS ||
            frame.timestampMs < nowCheck - AutoConfig.MAX_PAST_SKEW_MS
        ) return

        val key = frame.fromKeyHex.trim().lowercase()
        if (key.isEmpty() || key == self.publicKeyHex) return
        if (frame.type == ForwardedFrame.TYPE) {
            handleForwarded(incoming)
            return
        }
        if (frame.type == CallSignal.TYPE) {
            if (callController.isInitialized() && CallSignal.validTime(frame.timestampMs, nowCheck)) {
                CallSignal.open(frame, ::callKey)?.let { calls.receive(key, it) }
            }
            return
        }
        if (frame.type == ContactInvitation.ACCEPT) { handleContactAcceptance(frame, key); return }
        if (frame.type == ConversationKeySync.QUERY || frame.type == ConversationKeySync.REPLY) {
            handleKeyCheck(frame, key, viaRelay)
            return
        }
        val now = System.currentTimeMillis()
        val existing = store.peers.value.firstOrNull { it.publicKeyHex == key }
        val peer = ChatPeer(
            publicKeyHex = key,
            cryptoId = AutoConfig.cryptoIdFor(key),
            role = AutoConfig.roleFor(key),
            lastSeenAtMs = now,
            transport = incoming.transport,
            isSelf = false,
            displayName = existing?.displayName.orEmpty(),
            statusText = existing?.statusText.orEmpty(),
            avatarBase64 = existing?.avatarBase64.orEmpty(),
            profileVersion = existing?.profileVersion ?: 0L
        )

        when (frame.type) {
            "MSG_EDIT", "MSG_DELETE" -> handleMutation(frame, key)
            "PEER_HINTS" -> {
                if (frame.toKeyHex != self.publicKeyHex || frame.text.length > 4_000 ||
                    !allowPeerRequest(hintsReceived, key, now, 10_000)) return
                val wires = frame.text.split('\n', limit = 5)
                if (wires.size > 4) return
                for (wire in wires) {
                    val hello = ChatProtocol.decode(wire, AutoConfig.ROOM_ID) ?: continue
                    if (hello.type != "HELLO" || hello.fromKeyHex == self.publicKeyHex || !CommunityRoutes.nodeKey(hello.text)) continue
                    if (!withContext(Dispatchers.Default) { ChatProtocol.verify(hello) } || !communityRoutes.remember(hello, now)) continue
                    learnOverlayRoute(hello.fromKeyHex, hello.text, hello.timestampMs)
                    sendHello(hello.fromKeyHex) // an introduction does not by itself make anybody online
                }
                return
            }
            "PING" -> {
                if (!ConversationKeySync.validNonce(frame.id) || frame.text.isNotEmpty()) return
                if (allowPeerRequest(pingReplies, key, SystemClock.elapsedRealtime(), 1_000L)) {
                    signedFrame("PONG", frame.id, key)?.let { dispatchSigned(it) }
                }
            }
            "PONG" -> {
                if (!probes.accept(key, frame.text, SystemClock.elapsedRealtime(), incoming.transport)) return
                store.addPeer(peer)
            }
            "ROOM_MSG" -> {
                val (id, payload) = FieldCodec.decode(frame.text, 2) ?: return
                val room = rooms[id] ?: return
                if (ProtectedRoom.isMetadata(payload)) {
                    handleRoomMetadata(frame, key, room, payload, now)
                    return
                }
                if (frame.toKeyHex.isNotEmpty()) return
                val plaintext = room.open(key, payload) ?: return
                val message = ChatMessage(frame.id, key, peer.cryptoId, peer.role, plaintext, frame.timestampMs,
                    outgoing = false, delivery = "RECEIVED", conversationId = id)
                if (store.recordIncoming(message, peer)) {
                    applyEarlyMutation(message)
                    notifyIncoming(message, peer)
                }
            }
            "MSG" -> {
                val isPrivate = frame.toKeyHex.equals(self.publicKeyHex, ignoreCase = true)
                if (!isPrivate && !settings.state.value.communityJoined) return
                val opened = openIncomingPayload(frame, key) ?: return
                val conversationId = if (isPrivate) key else "general"
                val plain = if (isPrivate) privateMessageBody(opened, key) ?: return else opened
                if (plain.isBlank() || plain.length > AutoConfig.MAX_MESSAGE_CHARS) return
                val message = ChatMessage(
                    id = frame.id,
                    authorKeyHex = key,
                    authorCryptoId = AutoConfig.cryptoIdFor(key),
                    authorRole = AutoConfig.roleFor(key),
                    text = plain,
                    timestampMs = frame.timestampMs,
                    outgoing = false,
                    delivery = "RECEIVED",
                    conversationId = conversationId,
                    wire = ChatProtocol.encode(frame)
                )
                val duplicate = store.findMessage(frame.id)
                if (duplicate == null) {
                    if (store.recordIncoming(message, peer)) {
                        applyEarlyMutation(message)
                        sendAck(frame.id, key, viaRelay)
                        notifyIncoming(message, peer)
                    }
                } else if (isPrivate && !duplicate.outgoing && duplicate.conversationId == key && duplicate.wire == message.wire) {
                    // The original ACK can be lost, even when the first message was stored.
                    sendAck(frame.id, key, viaRelay)
                }
            }
            "HELLO" -> {
                if (frame.timestampMs !in now - CommunityRoutes.TTL..now + 30_000L) return
                if (CommunityRoutes.nodeKey(frame.text)) {
                    if (communityRoutes.remember(frame, now)) saveRoute(frame, now)
                    learnOverlayRoute(key, frame.text, frame.timestampMs)
                    if (allowPeerRequest(hintsSent, key, now, 45_000L)) communityRoutes.introductions(key, now)?.let { body ->
                        signedFrame("PEER_HINTS", body, key)?.let { dispatchSigned(it) }
                    }
                }
                store.addPeer(peer)
                if (_activeConversationId.value == key) requestKeyCheck(key)
                flushPrivateOutbox(key, routeImproved = existing == null || now - existing.lastSeenAtMs >= AutoConfig.PEER_TIMEOUT_MS)
                val lastReply = helloReplyAtMs[key] ?: 0L
                if ((existing == null || now - existing.lastSeenAtMs >= AutoConfig.PEER_TIMEOUT_MS) && now - lastReply >= HELLO_REPLY_COOLDOWN_MS) {
                    helloReplyAtMs[key] = now
                    sendHello(key)
                }
                sendProfile(key)
                requestHistory(key)
            }
            "ACK" -> {
                store.addPeer(peer)
                val message = store.findMessage(frame.text)
                if (message?.conversationId == "general" || (message?.conversationId == key && frame.toKeyHex == self.publicKeyHex)) {
                    store.updateDelivery(frame.text, "DELIVERED")
                }
            }
            "PROFILE" -> {
                val fields = FieldCodec.decode(ChatContentCipher.open(frame.text) ?: frame.text, 4) ?: return
                val version = fields[3].toLongOrNull() ?: 0L
                if (version <= (existing?.profileVersion ?: 0L)) return
                store.addPeer(
                    peer.copy(
                        displayName = fields[0].take(40),
                        statusText = fields[1].take(120),
                        avatarBase64 = fields[2].take(MAX_AVATAR_BASE64),
                        profileVersion = version
                    )
                )
            }
            "REACTION" -> {
                val isPrivate = frame.toKeyHex.equals(self.publicKeyHex, ignoreCase = true)
                if (!isPrivate && !settings.state.value.communityJoined) return
                val opened = openIncomingPayload(frame, key) ?: return
                val fields3 = FieldCodec.decode(opened, 3)
                val fields = fields3 ?: FieldCodec.decode(opened, 2) ?: return
                val expectedConversation = if (isPrivate) key else "general"
                if (store.findMessage(fields[0])?.conversationId != expectedConversation) return
                val remove = fields3?.get(2) == "1"
                store.addPeer(peer)
                store.addReaction(fields[0], ChatReaction(fields[1].take(8), key), remove = remove)
            }
            "FILE" -> withContext(fileIO) { handleFileFrame(key, peer, frame) }
            "HISTORY_REQ" -> {
                val fields = FieldCodec.decode(ChatContentCipher.open(frame.text) ?: frame.text, 3) ?: return
                val since = fields[1].toLongOrNull() ?: return
                store.addPeer(peer)
                respondHistory(fields[0], since, key)
            }
            "HISTORY" -> {
                store.addPeer(peer)
                processHistoryBatch(key, frame.text)
            }
            else -> store.addPeer(peer)
        }
        recompute()
    }

    private fun privateMessageBody(opened: String, author: String): String? =
        FieldCodec.decode(opened, 2)?.takeIf { it[0].equals(author, ignoreCase = true) }?.get(1)

    private fun notifyIncoming(message: ChatMessage, peer: ChatPeer) {
        val app = getApplication<Application>() as? ZdtChatApp ?: return
        if (app.chatVisible || !settings.state.value.messages || store.findMessage(message.id)?.deleted != false) return
        val id = message.conversationId
        if (id == "general" && !settings.state.value.communityJoined) return
        val title = if (id == "general") "Сообщество ZDT-D"
            else rooms[id]?.name ?: peer.displayName.ifBlank { "Личный чат" }
        ChatNotifications.post(app, id, title, message.attachment != null)
    }

    internal fun openNotificationChat(id: String): Boolean {
        if ((id == "general" && settings.state.value.communityJoined) || rooms.containsKey(id) ||
            store.conversations.value.any { it.id == id && it.type == ChatType.PRIVATE }) {
            openConversation(id)
            return true
        }
        return false
    }

    private fun handleFileFrame(fromKey: String, peer: ChatPeer, frame: ChatFrame) {
        val privateChat = frame.toKeyHex.isNotEmpty()
        if (!privateChat && !settings.state.value.communityJoined) return
        val opened = openIncomingPayload(frame, fromKey) ?: return
        val fields = FieldCodec.decode(opened, 7)
        if (fields == null) {
            if (privateChat) AttachmentWire.receiptId(opened)?.let { wireId ->
                store.updateAttachmentSend("file-$wireId", 0, "DELIVERED", confirmedBy = fromKey)
            }
            return
        }
        val chunk = AttachmentWire.decode(fields) ?: return
        val (wireId, name, mime, wireSize, index, total) = chunk
        val size = wireSize.toLong()
        val conversation = if (privateChat) fromKey else "general"
        val id = AutoConfig.sha256Hex("attachment:$fromKey:${frame.toKeyHex.lowercase()}:$wireId").take(32)
        val messageId = "file-$id"
        val existingMessage = store.findMessage(messageId)
        if (existingMessage?.deleted == true) return
        val existing = existingMessage?.attachment
        if (existing != null) {
            if (existing.name != name || existing.mime != mime || existing.sizeBytes != size || existing.chunksTotal != total || existing.warning.isNotBlank()) return
            if (existing.localPath.isNotBlank()) {
                if (privateChat && index == total - 1 && File(existing.localPath).isFile) sendAttachmentReceipt(fromKey, id, wireId)
                return
            }
        }

        val kind = MediaGuard.declaredKind(mime, name)
        fun incomingMessage(attachment: ChatAttachment) = ChatMessage(
            id = messageId, authorKeyHex = fromKey, authorCryptoId = peer.cryptoId, authorRole = peer.role,
            text = "", timestampMs = frame.timestampMs, outgoing = false, delivery = "RECEIVED",
            conversationId = conversation, attachment = attachment,
        )
        val attachment = ChatAttachment(id, name, mime, size, total, kind = kind)
        val output = File(File(attachmentsDir, id), "payload")

        fun finish(bytes: ByteArray?) {
            if (!privateChat && !settings.state.value.communityJoined) return
            val warning = when {
                bytes == null || bytes.size.toLong() != size -> "Не удалось собрать файл."
                kind != AttachmentKind.FILE && !MediaGuard.matchesDeclared(MediaGuard.inspect(bytes), kind, mime, name) -> MEDIA_WARNING
                runCatching { output.parentFile?.mkdirs(); output.writeBytes(bytes) }.isFailure -> "Не удалось сохранить файл."
                else -> ""
            }
            val path = output.absolutePath.takeIf { warning.isEmpty() }.orEmpty()
            val stored = if (existing == null) {
                store.recordIncoming(incomingMessage(attachment.copy(chunksReceived = total, localPath = path, warning = warning)), peer)
            } else store.recordAttachment(id, total, total, path, warning)
            val completed = if (stored && path.isNotEmpty()) store.findMessage(messageId)?.takeIf { it.attachment?.localPath == path } else null
            if (completed == null) {
                output.delete()
                output.parentFile?.delete()
            } else {
                if (privateChat) sendAttachmentReceipt(fromKey, id, wireId)
                notifyIncoming(completed, peer)
            }
        }

        // Don't create a cache directory or write bytes twice for an inline file.
        if (total == 1) {
            finish(chunk.bytes)
            return
        }

        val now = SystemClock.elapsedRealtime()
        val expired = transferParts.filterValues { now - it.touched > 15 * 60_000L }
        expired.forEach { (expiredId, transfer) ->
            val expiredDir = File(incomingPartsDir, expiredId)
            transfer.parts.forEach { File(expiredDir, "$it.part").delete() }
            expiredDir.delete()
            transferParts.remove(expiredId)
        }
        val transfer = transferParts[id] ?: run {
            if (transferParts.size >= 8) return
            IncomingTransfer(name, mime, size, total, conversation).also { transferParts[id] = it }
        }
        if (transfer.name != name || transfer.mime != mime || transfer.size != size || transfer.total != total || transfer.conversation != conversation) return
        if (index in transfer.parts) return
        val dir = File(incomingPartsDir, id).apply { mkdirs() }
        val part = File(dir, "$index.part")
        if (runCatching { part.writeBytes(chunk.bytes) }.isFailure) {
            part.delete()
            if (transfer.parts.isEmpty()) { transferParts.remove(id); dir.delete() }
            return
        }
        transfer.parts.add(index)
        transfer.touched = now
        if (transfer.parts.size == total) {
            val complete = runCatching {
                val bytes = ByteArray(size.toInt())
                var offset = 0
                for (i in 0 until total) {
                    val piece = File(dir, "$i.part")
                    java.io.DataInputStream(piece.inputStream()).use { input ->
                        val length = piece.length()
                        check(length in 1..(bytes.size - offset).toLong())
                        input.readFully(bytes, offset, length.toInt())
                        check(input.read() == -1)
                        offset += length.toInt()
                    }
                }
                check(offset == bytes.size)
                bytes
            }.getOrNull()
            transfer.parts.forEach { File(dir, "$it.part").delete() }
            dir.delete()
            transferParts.remove(id)
            finish(complete)
        } else if (existing == null) {
            store.recordIncoming(incomingMessage(attachment.copy(chunksReceived = transfer.parts.size)), peer)
        } else if (transfer.parts.size * 100 / total != existing.chunksReceived * 100 / total) {
            store.recordAttachment(id, transfer.parts.size, total, "", persist = false)
        }
    }

    private fun sendAttachmentReceipt(peer: String, localId: String, wireId: String) {
        if (!allowPeerRequest(attachmentReceipts, localId, SystemClock.elapsedRealtime(), 1_000L)) return
        val key = synchronized(keyLock) { storedKey(peer) }
        if (key != null && key.bytes == null) return
        val sealed = runCatching { SendPolicy(key?.bytes).seal(AttachmentWire.receipt(wireId)) }.getOrNull() ?: return
        signedFrame("FILE", sealed, peer)?.let { dispatchSigned(it) }
    }

    private fun InputStream.readBounded(): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) return output.toByteArray()
            if (output.size() + n > MAX_ATTACHMENT_BYTES) return null
            output.write(buffer, 0, n)
        }
    }

    // ------------------------------------------------------------------
    // Вспомогательное
    // ------------------------------------------------------------------

    private fun updateStatus(status: TransportStatus) {
        val previous = statusById.put(status.name, status)
        if (status.available && (previous?.available != true || status.peers > previous.peers)) {
            viewModelScope.launch(Dispatchers.IO) { flushPrivateOutbox(routeImproved = true) }
        }
        recompute()
    }

    private fun activePeers(now: Long): List<ChatPeer> = if (transportsAttached) {
        store.onlinePeers(now).filter { it.isSelf || it.lastSeenAtMs >= presenceSince }
    } else listOf(self)

    private fun recompute() {
        val now = System.currentTimeMillis()
        val counters = store.counters.value
        val communityJoined = settings.state.value.communityJoined
        val online = activePeers(now)
        val statuses = transports.map { statusById[it.name] ?: TransportStatus(it.name, false, "Нет статуса") }
        val availableCount = statuses.count { it.available }
        val hasRemotePeers = online.any { !it.isSelf }
        val roundNow = SystemClock.elapsedRealtime()
        val probing = statuses.any { it.probing } || roundNow - pollStartedAt in 0..8_000L
        val external = statuses.any { it.available && it.name != "LAN" }
        val label = when {
            !transportsAttached -> "Подключение…"
            hasRemotePeers && !external && statuses.any { it.name == "LAN" && it.available } -> "Локальная сеть"
            hasRemotePeers -> "В сети"
            probing || (transportsAttached && roundNow - connectedSince < 22_000L && !external) -> "Подключение…"
            availableCount == 0 -> "Нет соединения"
            !hasRemotePeers -> "Ожидание пиров"
            else -> "В сети"
        }
        _uiState.value = ChatUiState(
            self = self.copy(
                displayName = profile.displayName,
                statusText = profile.statusText,
                avatarBase64 = profile.avatarBase64,
                profileVersion = profile.version
            ),
            messages = store.messages.value.filter {
                it.conversationId == _activeConversationId.value && (communityJoined || it.conversationId != "general")
            },
            onlinePeers = online,
            onlineCount = online.count { !it.isSelf },
            transports = statuses,
            connectionLabel = label,
            sentCount = counters.sent,
            receivedCount = counters.received,
            uptimeMs = maxOf(0L, now - counters.startedAtMs),
            statusText = if (!transportsAttached) {
                "Авто-конфигурация…"
            } else {
                "Активные транспорты: $availableCount/${statuses.size} • онлайн: ${online.count { !it.isSelf }}"
            },
            peerCount = store.peers.value.size,
            me = profile,
            conversations = store.conversations.value.filter { it.id != self.publicKeyHex && !it.id.startsWith("room-") && (communityJoined || it.id != "general") }
                .map { it.copy(security = security(it.id)) } + rooms.values.map { room ->
                    val summary = store.conversations.value.firstOrNull { it.id == room.id } ?: ChatConversation(room.id, ChatType.ROOM)
                    summary.copy(type = ChatType.ROOM, displayName = room.name, peerKeyHex = "", avatarBase64 = room.avatarBase64)
                },
            activeConversationId = _activeConversationId.value,
            knownPeers = store.peers.value,
            attachmentNotice = attachmentNotice,
            peerLatencies = probes.snapshot(roundNow),
            pollingPeers = probing,
            qrRepairPeer = synchronized(keyLock) { repairOffer?.second },
            communityJoined = communityJoined,
        )
    }

    fun clearHistory() {
        store.clearMessages()
        recompute()
    }

    override fun onCleared() {
        if (callController.isInitialized()) calls.foreground(false)
        tickerJob?.cancel()
        transportJob?.cancel()
        transports.forEach { runCatching { it.stop() } }
        store.close()
    }

    private fun addGenesisMessages() {
        val key = AutoConfig.sha256Hex("zdtd-genesis")
        val cryptoId = AutoConfig.cryptoIdFor(key)
        val now = System.currentTimeMillis()
        store.addMessage(
            ChatMessage(
                id = "genesis-rules-v1",
                authorKeyHex = key,
                authorCryptoId = cryptoId,
                authorRole = ChatRole.ADMIN,
                text = "Пожалуйста, соблюдайте правила чата. Спасибо!",
                timestampMs = now,
                outgoing = false,
                delivery = "SYSTEM"
            )
        )
        store.addMessage(
            ChatMessage(
                id = "genesis-welcome-v1",
                authorKeyHex = key,
                authorCryptoId = AutoConfig.sha256Hex("zdtd-genesis-node").take(64),
                authorRole = ChatRole.NODE,
                text = "Общий чат ZDT-D подключён. Настройки применяются автоматически.",
                timestampMs = now + 1,
                outgoing = false,
                delivery = "SYSTEM"
            )
        )
    }

    private fun ByteArray.toLowerHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        const val TICK_MS = 4_000L
        const val HELLO_REPLY_COOLDOWN_MS = 60_000L
        const val HISTORY_PERIOD_MS = 120_000L
        const val HISTORY_RESPOND_COOLDOWN_MS = 60_000L
        const val HISTORY_WINDOW_MS = 30L * 24 * 60 * 60 * 1000
        const val HISTORY_LIMIT = 200
        const val HISTORY_BATCH_SIZE = 8
        const val HISTORY_BATCH_WIRE_BYTES = 16_000
        const val MAX_ATTACHMENT_BYTES = MediaGuard.MAX_BYTES
        const val MEDIA_WARNING = "Вложение заблокировано: формат не поддерживается, не совпадает с содержимым или файл повреждён. Поддерживаются JPEG, PNG и MP4."
        const val MAX_AVATAR_BASE64 = 60_000
    }
}
