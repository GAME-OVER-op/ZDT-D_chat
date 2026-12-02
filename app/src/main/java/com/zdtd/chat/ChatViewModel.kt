package com.zdtd.chat

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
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
import com.zdtd.chat.core.ReplyPayload
import com.zdtd.chat.core.isTextFrame
import com.zdtd.chat.core.replyReference
import com.zdtd.chat.core.CommunityRoutes
import com.zdtd.chat.core.OverlayDiscovery
import com.zdtd.chat.core.TransportStatus
import com.zdtd.chat.crypto.Ed25519
import com.zdtd.chat.store.AccountIdentity
import com.zdtd.chat.store.AttachmentTransferState
import com.zdtd.chat.store.ChatStore
import com.zdtd.chat.store.RelayCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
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
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Base64
import java.util.BitSet
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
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

internal enum class ChatStartup { LOADING, READY, FAILED }

class ChatViewModel internal constructor(
    application: Application,
    deferStartup: Boolean = false,
    private val startupIO: CoroutineDispatcher = Dispatchers.IO,
) : AndroidViewModel(application) {

    private val profileFile = File(application.filesDir, "zdtd_profile.txt")
    private val attachmentsDir = File(application.filesDir, "attachments")
    private val attachmentSends = Semaphore(2)
    private val attachmentReplies = Semaphore(8)
    private val attachmentReceipts = ConcurrentHashMap<String, Long>()
    private val attachmentDiskLock = Any()
    private val attachmentDiskReservations = HashMap<String, Long>()
    private class OutgoingAttachment(val peer: String, val digest: String, val total: Int) {
        val feedback = Channel<AttachmentWire.Control>(Channel.CONFLATED)
        @Volatile var received = false
    }
    private val outgoingAttachments = ConcurrentHashMap<String, OutgoingAttachment>()
    private val attachmentResumeLock = Any()
    @Volatile private var attachmentResumeRunning = false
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
    @Volatile private var repairOffer: Pair<String, String>? = null // (offer id, signed recipient)
    private var refusedOffer: Pair<String, String>? = null

    private lateinit var mnemonic: List<String>
    private lateinit var signSeed: ByteArray
    private lateinit var pairing: SharedPreferences
    private lateinit var savedRoutes: SharedPreferences

    @Volatile private var profile = ProfileData()
    lateinit var self: ChatPeer
        private set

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

    private lateinit var store: ChatStore
    private val _startup = MutableStateFlow(ChatStartup.LOADING)
    internal val startup: StateFlow<ChatStartup> = _startup.asStateFlow()
    private var startupJob: Job? = null

    private val _uiState = MutableStateFlow(
        ChatUiState(
            self = ChatPeer("", "", ChatRole.PEER, 0L, "LOCAL", isSelf = true),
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

    private val uiStateLock = Any()
    // Reuse the active list across status, presence, and timer changes.
    private var displayedHistory: List<ChatMessage>? = null
    private var indexedSummaries: List<ChatConversation>? = null
    private var summariesById = emptyMap<String, ChatConversation>()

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
    @Volatile private var pollStartedAt = -60_000L
    private val roomPrefs = application.getSharedPreferences("protected_rooms", Context.MODE_PRIVATE)
    private val roomLock = Any()
    private val rooms = ConcurrentHashMap<String, ProtectedRoom>()
    private val roomMetadataReplies = ConcurrentHashMap<String, Long>()
    private val roomHistoryReplies = ConcurrentHashMap<String, Long>()
    @Volatile private var roomHistoryRequest: Pair<String, String>? = null
    private var roomMetadataSyncJob: Job? = null
    private val profileSentAtMs = ConcurrentHashMap<String, Long>()
    private val historyRespondedAtMs = ConcurrentHashMap<String, Long>()
    private data class IncomingTransfer(val assembly: AttachmentWire.Assembly, val peer: String,
        var touched: Long = SystemClock.elapsedRealtime())
    private val transferParts = HashMap<String, IncomingTransfer>()
    private val fileIO = Dispatchers.IO.limitedParallelism(1)
    private val incomingIO = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var attachmentNotice = ""
    private val historyVotes = ConcurrentHashMap<String, ConcurrentHashMap<String, MutableSet<String>>>()
    private val lastHistoryRequestAtMs = AtomicLong()
    private data class TransportSession(val transports: List<ChatTransport> = emptyList(),
        val presenceSince: Long = Long.MAX_VALUE, val connectedSince: Long = 0L)
    @Volatile private var session = TransportSession()
    private val transports: List<ChatTransport> get() = session.transports
    @Volatile private var transportJob: Job? = null
    private var tickerJob: Job? = null
    // The requested list can change again before the previous native transport has stopped.
    private var requestedTransports: List<ChatTransport> = emptyList()
    private var transportTransition: Job? = null

    init {
        if (deferStartup) {
            startupJob = viewModelScope.launch {
                try {
                    pendingShutdown()?.join()
                    withContext(startupIO) {
                        val context = currentCoroutineContext()
                        loadInitialState(application) { context.ensureActive() }
                    }
                    finishStartup(application)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _startup.value = ChatStartup.FAILED
                } finally {
                    if (_startup.value != ChatStartup.READY && ::store.isInitialized) {
                        withContext(NonCancellable + Dispatchers.IO) { store.close() }
                    }
                }
            }
        } else {
            loadInitialState(application) {}
            finishStartup(application)
        }
    }

    private fun loadInitialState(application: Application, checkActive: () -> Unit) {
        mnemonic = AccountIdentity(application).loadOrCreateMnemonic()
        signSeed = YggCryptoEngine.sha256Bytes(("zdtd-sign:v1:" + mnemonic.joinToString(" ")).toByteArray(Charsets.UTF_8))
        val signingPublicKeyHex = Ed25519.publicKeyFromSeed(signSeed).toLowerHex()
        pairing = application.getSharedPreferences("pairing_$signingPublicKeyHex", Context.MODE_PRIVATE)
        savedRoutes = application.getSharedPreferences("community_routes_$signingPublicKeyHex", Context.MODE_PRIVATE)
        profile = loadProfile()
        self = ChatPeer(signingPublicKeyHex, AutoConfig.cryptoIdFor(signingPublicKeyHex),
            AutoConfig.roleFor(signingPublicKeyHex), System.currentTimeMillis(), "LOCAL", isSelf = true,
            displayName = profile.displayName, statusText = profile.statusText, avatarBase64 = profile.avatarBase64,
            profileVersion = profile.version)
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
        store = ChatStore(File(application.filesDir, "zdtd_chat_store.txt"))
        checkActive()
        store.addPeer(self)
        if (store.messages.value.isEmpty()) addGenesisMessages()
        // Legacy private messages used our own key as the conversation ID.
        store.migrateIncomingConversations(self.publicKeyHex)
        warmConversationKeys(store.snapshots.value.conversations)
        recompute(refreshUptime = true)
    }

    private fun finishStartup(application: Application) {
        viewModelScope.launch(Dispatchers.Default) { store.snapshots.collect { recompute() } }
        startAttachmentMaintenance()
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
                        lastHistoryRequestAtMs.set(0L)
                        historyRequestedFrom.clear()
                        viewModelScope.launch(Dispatchers.IO) { requestHistory() }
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
        _startup.value = ChatStartup.READY
    }

    // ------------------------------------------------------------------
    // Транспорты
    // ------------------------------------------------------------------

    fun attachTransports(list: List<ChatTransport>) {
        if (_startup.value != ChatStartup.READY) return
        val next = list.distinctBy { it.name }
        if (requestedTransports == next) return
        requestedTransports = next
        transportTransition?.cancel()
        detachTransportSession()
        recompute()
        if (next.isEmpty()) return
        val previousShutdown = pendingShutdown()
        transportTransition = viewModelScope.launch {
            previousShutdown?.join()
            startTransportSession(next)
        }
    }

    private fun detachTransportSession(storeToClose: ChatStore? = null) {
        tickerJob?.cancel()
        tickerJob = null
        val oldJob = transportJob
        oldJob?.cancel()
        transportJob = null
        val old = transports
        session = TransportSession()
        pollStartedAt = -60_000L
        probes.clear()
        historyRequestedFrom.clear()
        pingReplies.clear()
        statusById.clear()
        helloReplyAtMs.clear()
        // Все эти лимиты привязаны к маршруту: после смены сети HISTORY_REQ не должен глушиться.
        lastHistoryRequestAtMs.set(0L)
        historyRespondedAtMs.clear()
        roomMetadataReplies.clear()
        roomHistoryReplies.clear()
        historyVotes.clear()
        roomHistoryRequest = null
        roomMetadataSyncJob?.cancel()
        roomMetadataSyncJob = null
        if (old.isNotEmpty() || storeToClose != null) queueShutdown(oldJob, old, storeToClose)
    }

    private fun startTransportSession(next: List<ChatTransport>) {
        synchronized(keyLock) { keys.values.forEach { it?.sync?.routeChanged() } }
        session = TransportSession(next, System.currentTimeMillis(), SystemClock.elapsedRealtime())
        next.forEach { statusById[it.name] = TransportStatus(it.name, false, "Ожидание…") }

        transportJob = viewModelScope.launch {
            for (transport in next) {
                launch(incomingIO, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        transport.incoming.collect { handleIncoming(it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Do not stop the other transports if one receive flow fails.
                    }
                }
                launch {
                    try {
                        transport.start()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        updateStatus(TransportStatus(transport.name, false, "Ошибка запуска"))
                    }
                }
                launch {
                    runCatching {
                        transport.status.flowOn(Dispatchers.IO).collect { updateStatus(it) }
                    }
                }
            }
            launch(Dispatchers.IO) {
                restoreRoutes()
                resendInvitations()
                flushPrivateOutbox(routeImproved = true)
                val activeRoom = _activeConversationId.value
                if (rooms.containsKey(activeRoom)) syncActiveRoomMetadata(activeRoom)
                delay(1_500)
                sendHello()
                sendProfile()
                requestHistory()
            }
            launch(Dispatchers.IO) { resumeOutgoingAttachments() }
        }
        startTicker()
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
                if (transports.isNotEmpty()) requestHistory()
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
                outgoingAttachments.values.map { it.peer }.distinct().forEach { requestKeyCheck(it) }
                resendInvitations()
                flushPrivateOutbox()
                recompute(refreshUptime = true)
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

    @Volatile private var packedAvatar: Pair<String, String>? = null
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

    fun sendText(text: String) { sendPublicText(text, "") }

    fun sendReply(conversationId: String, text: String, replyToId: String): Boolean {
        val target = store.findMessage(replyToId)?.takeIf { it.conversationId == conversationId && !it.deleted }
            ?.replyReference()?.takeIf(ReplyPayload::validTarget) ?: return false
        return when {
            conversationId == "general" -> sendPublicText(text, target)
            conversationId.startsWith("room-") -> sendRoomText(conversationId, text, target)
            else -> sendPrivateText(conversationId, text, target)
        }
    }

    private fun sendPublicText(text: String, target: String): Boolean {
        if (!settings.state.value.communityJoined) return false
        val body = text.trim()
        if (ContactInvitation.PREFIX in body || ProtectedRoom.INVITE_PREFIX in body) return false
        if (body.isEmpty() || body.length > AutoConfig.MAX_MESSAGE_CHARS) return false
        val payload = if (target.isEmpty()) body else ReplyPayload(body, target).encode(self.publicKeyHex)
        val signed = signedFrame(if (target.isEmpty()) "MSG" else ReplyPayload.TYPE, ChatContentCipher.seal(payload)) ?: return false
        val message = ChatMessage(
            id = signed.id,
            authorKeyHex = self.publicKeyHex,
            authorCryptoId = self.cryptoId,
            authorRole = self.role,
            text = body,
            timestampMs = signed.timestampMs,
            outgoing = true,
            delivery = if (transports.isEmpty()) "LOCAL" else "SENDING",
            wire = ChatProtocol.encode(signed),
            replyToId = target,
        )
        if (!store.recordOutgoing(message)) return false
        if (message.delivery == "SENDING") dispatchSigned(signed) { accepted ->
            store.updateDelivery(message.id, if (accepted) "SENT" else "FAILED")
        }
        recompute()
        return true
    }

    fun sendImage(uri: Uri, conversationId: String = "general") = sendAttachment(uri, AttachmentKind.IMAGE, conversationId)

    fun sendVideo(uri: Uri, conversationId: String = "general") = sendAttachment(uri, AttachmentKind.VIDEO, conversationId)

    fun sendFile(uri: Uri, conversationId: String = "general") = sendAttachment(uri, AttachmentKind.FILE, conversationId)

    fun sendVoiceNote(conversationId: String, uri: Uri): Boolean {
        val app = getApplication<Application>()
        val segments = uri.pathSegments
        if (uri.scheme != "content" || uri.authority != "${app.packageName}.fileprovider" ||
            segments.size != 2 || segments.first() != "voice-drafts" ||
            !segments.last().matches(Regex("voice-[0-9]+\\.m4a")) || sendPolicy(conversationId) == null) return false
        val draft = File(app.cacheDir, "voice-drafts/${segments.last()}")
        if (!draft.isFile || !attachmentSends.tryAcquire()) return false
        viewModelScope.launch(Dispatchers.IO) {
            prepareAndSendAttachment(uri, AttachmentKind.FILE, conversationId)
        }.invokeOnCompletion {
            draft.delete()
            attachmentSends.release()
        }
        return true
    }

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
        val id = ChatProtocol.newId()
        var reserved = ATTACHMENT_RESERVATION_STEP
        if (!reserveAttachmentDisk(id, reserved)) {
            reportAttachmentNotice(ATTACHMENT_STORAGE_WARNING)
            return
        }
        val localDir = File(attachmentsDir, id)
        val localFile = File(localDir, "payload")
        val pendingFile = File(localDir, "payload.part")
        var savedMessage: ChatMessage? = null
        try {
            if (!localDir.mkdirs()) throw IOException("attachment directory")
            val digest = MessageDigest.getInstance("SHA-256")
            val context = currentCoroutineContext()
            var size = 0
            val input = cr.openInputStream(uri) ?: throw IOException("attachment stream")
            input.use {
                pendingFile.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        context.ensureActive()
                        val n = it.read(buffer)
                        if (n < 0) break
                        if (n == 0) throw IOException("empty attachment read")
                        size += n
                        if (size > AttachmentWire.MAX_BYTES) {
                            reportAttachmentNotice("Файл больше 128 МиБ.")
                            return
                        }
                        if (size > reserved) {
                            reserved = ((size + ATTACHMENT_RESERVATION_STEP - 1) / ATTACHMENT_RESERVATION_STEP) * ATTACHMENT_RESERVATION_STEP
                            if (!reserveAttachmentDisk(id, reserved)) {
                                reportAttachmentNotice(ATTACHMENT_STORAGE_WARNING)
                                return
                            }
                        }
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                }
            }
            if (size == 0) {
                reportAttachmentNotice("Нельзя отправить пустой файл.")
                return
            }
            val expected = requested.takeIf { it != AttachmentKind.FILE } ?: MediaGuard.declaredKind(declared, name)
            val m4a = expected == AttachmentKind.FILE && MediaGuard.isM4a(name, declared)
            val largeMedia = size > MediaGuard.MAX_BYTES
            val media = if (!largeMedia && (expected != AttachmentKind.FILE || m4a)) MediaGuard.inspectFile(pendingFile, m4a) else null
            if (!largeMedia && ((m4a && media == null) ||
                    (expected != AttachmentKind.FILE && !MediaGuard.matchesDeclared(media, expected, declared, name)))) {
                reportAttachmentNotice(MEDIA_WARNING)
                return
            }
            val mime = media?.mime ?: if (largeMedia && expected != AttachmentKind.FILE) {
                val prefix = if (expected == AttachmentKind.IMAGE) "image/" else "video/"
                declared.substringBefore(';').trim().lowercase().takeIf { value ->
                    value.startsWith(prefix) && value.length in (prefix.length + 1)..120 && value.all { it in '!'..'~' }
                } ?: "$prefix*"
            } else "application/octet-stream"
            val policy = sendPolicy(conversationId) ?: return
            val sha256 = with(AttachmentWire) { digest.digest().toHex() }
            val manifest = AttachmentWire.v2Manifest(id, name, mime, size, sha256)
            if (!pendingFile.renameTo(localFile)) throw IOException("attachment rename")
            val message = ChatMessage(
                id = "file-$id", authorKeyHex = self.publicKeyHex, authorCryptoId = self.cryptoId, authorRole = self.role,
                text = "", timestampMs = System.currentTimeMillis(), outgoing = true, delivery = "SENDING",
                conversationId = conversationId,
                attachment = ChatAttachment(
                    id = id, name = name, mime = mime, sizeBytes = size.toLong(),
                    chunksTotal = manifest.total, localPath = localFile.absolutePath, kind = media?.kind ?: AttachmentKind.FILE,
                    sha256 = sha256,
                ),
            )
            if (!store.recordOutgoing(message)) {
                reportAttachmentNotice("Не удалось сохранить сообщение с вложением.")
                return
            }
            savedMessage = message
            val alias = message.replyReference()
            if (alias != message.id) store.putMessageAlias(alias, message.id)
            releaseAttachmentDisk(id) // The completed file is now counted by its on-disk size.
            sendStoredAttachment(message, localFile, manifest, policy)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reportAttachmentNotice("Не удалось прочитать или сохранить вложение на устройстве.")
        } finally {
            if (savedMessage == null) {
                pendingFile.delete()
                localFile.delete()
                localDir.delete()
            }
            releaseAttachmentDisk(id)
        }
    }

    private suspend fun sendStoredAttachment(message: ChatMessage, file: File, manifest: AttachmentWire.Manifest,
        policy: SendPolicy, resume: AttachmentTransferState? = null) {
        val total = manifest.total
        val conversation = message.conversationId
        val recipient = conversation.takeUnless { it == "general" }.orEmpty()
        val pending = if (recipient.isEmpty()) null else OutgoingAttachment(recipient, manifest.sha256, total)
        if (pending != null) outgoingAttachments[manifest.id] = pending
        val state = AttachmentTransferState(
            id = manifest.id, localPath = file.absolutePath, sha256 = manifest.sha256, total = total,
            conversationId = conversation, outgoing = true,
        )
        val sentParts = BitSet(total)
        // Отказываемся восстанавливаться из состояния с чужим id, хэшем, путём или числом частей.
        val restorable = resume != null && resume.id == manifest.id && resume.sha256 == manifest.sha256 &&
            resume.total == total && resume.conversationId == conversation && resume.localPath == file.absolutePath
        if (restorable && resume != null) {
            for (index in 0 until total) if (resume.parts[index]) sentParts.set(index)
        } else store.recordAttachmentTransfer(state)
        var broadcastAccepted = false
        var completeAttempts = 0
        var progress = sentParts.cardinality()
        var shownPercent = progress * 100 / total
        var singleFrame: ChatFrame? = null
        var repairBudget = total
        var rejected = false
        var sawMissing = false
        var legacyRetried = false
        var gapsFromRestart: BitSet? = null

        fun delivered() = pending?.received == true

        fun mayContinue() = synchronized(keyLock) {
            if (recipient.isEmpty()) return@synchronized settings.state.value.communityJoined
            val current = storedKey(recipient)
            if (policy.key == null) current == null
            else current?.bytes === policy.key && current.sync?.allowsContinuation() == true
        }

        suspend fun rememberPart(index: Int) {
            if (sentParts[index]) return
            sentParts.set(index)
            progress = sentParts.cardinality()
            val percent = progress * 100 / total
            store.markAttachmentTransferPart(manifest.id, true, index, progress == 1 || percent != shownPercent)
            if (percent > shownPercent) {
                shownPercent = percent
                store.updateAttachmentSend(message.id, progress)
            }
        }

        suspend fun sendParts(routes: List<ChatTransport>, missing: BitSet? = null): Boolean = RandomAccessFile(file, "r").use { input ->
            var working = routes
            var index = missing?.nextSetBit(0) ?: 0
            var sent = 0
            while (index in 0 until total) {
                if (working.isEmpty() || !mayContinue()) return@use false
                if (pending != null && delivered()) return@use true
                val frame = singleFrame ?: signedFrame("FILE", policy.seal(AttachmentWire.encodePart(
                    manifest, index, AttachmentWire.readPart(input, manifest, index))), recipient) ?: return@use false
                if (total == 1) singleFrame = frame
                // A broadcast needs coverage on every available transport. Never count a mix of
                // unrelated successful writes as one complete route.
                working = if (working.size == 1) working.filter { sendAttachmentFrame(it, frame) } else supervisorScope {
                    working.map { route -> async { route.takeIf { sendAttachmentFrame(route, frame) } } }.awaitAll().filterNotNull()
                }
                if (working.isEmpty()) return@use false
                rememberPart(index)
                index = missing?.nextSetBit(index + 1) ?: index + 1
                if (++sent % 4 == 0 && index in 0 until total) {
                    delay(if (working.any { it.name == "YGG" || it.name == "LAN" }) 60L else 30L)
                }
            }
            working.isNotEmpty()
        }

        suspend fun awaitFeedback(waitMs: Long = ATTACHMENT_ACK_WAIT_MS): AttachmentWire.Control? {
            if (delivered()) return AttachmentWire.Control.Received(manifest.reference)
            val response = withTimeoutOrNull(waitMs) { pending?.feedback?.receive() }
            if (response is AttachmentWire.Control.Rejected) rejected = true
            if (response is AttachmentWire.Control.Missing) sawMissing = true
            return response
        }

        try {
            withTimeoutOrNull(AttachmentWire.sendTimeoutMs(total)) {
                val routes = attachmentRoutes(recipient, total == 1)
                if (restorable && pending != null && !delivered() && sentParts.cardinality() < total) {
                    // После перезапуска спрашиваем получателя, какие части действительно у него есть:
                    // список отправленных самим собой частей не доказывает, что они сохранились.
                    for (route in routes.take(2)) {
                        val probe = signedFrame("FILE", policy.seal(AttachmentWire.encodeControl(
                            AttachmentWire.Control.Check(manifest.reference))), recipient) ?: break
                        if (!sendAttachmentFrame(route, probe)) continue
                        val response = withTimeoutOrNull(2_000L) { pending.feedback.receive() }
                        val parts = (response as? AttachmentWire.Control.Missing)?.parts
                        if (parts != null && !parts.isEmpty && parts.length() <= total) {
                            gapsFromRestart = parts
                            sawMissing = true
                            break
                        }
                    }
                }
                if (pending == null) {
                    broadcastAccepted = sendParts(routes)
                    if (!broadcastAccepted && progress > 0 && mayContinue()) {
                        // No per-recipient ACK exists for a broadcast. Recover a failed write once.
                        delay(350L)
                        broadcastAccepted = sendParts(attachmentRoutes(recipient, total == 1))
                    }
                } else {
                    var gaps = gapsFromRestart
                    for (route in routes.take(3)) {
                        if (delivered() || rejected || !mayContinue()) break
                        val requested = gaps
                        gaps = null
                        var completedRound = false
                        val work = requested ?: BitSet(total).apply { set(0, total); andNot(sentParts) }
                        if (requested == null || work.cardinality() <= repairBudget) {
                            if (sendParts(listOf(route), work.takeIf { !it.isEmpty })) {
                                if (requested != null) repairBudget -= requested.cardinality()
                                completedRound = true
                                completeAttempts++
                                store.updateAttachmentSend(message.id, total, "WAIT_ACK")
                                awaitFeedback(1_500L)
                            }
                        }
                        if (!completedRound && progress == 0 && requested == null) continue
                        // Probe even after a failed write: earlier parts may already be on disk.
                        // Carry the missing set to the next transport instead of starting over.
                        for (repairAttempt in 0 until 3) {
                            if (delivered() || rejected || !mayContinue()) break
                            val probe = signedFrame("FILE", policy.seal(AttachmentWire.encodeControl(
                                AttachmentWire.Control.Check(manifest.reference))), recipient) ?: break
                            if (!sendAttachmentFrame(route, probe)) break
                            val response = awaitFeedback()
                            if (total == 1 && repairAttempt == 0 && response == null && repairBudget > 0 && !delivered()) {
                                // The receiver cannot report a missing part if it saw no data at all.
                                repairBudget--
                                if (sendParts(listOf(route))) awaitFeedback()
                                continue
                            }
                            val parts = (response as? AttachmentWire.Control.Missing)?.parts ?: continue
                            gaps = parts
                            if (parts.cardinality() > repairBudget) break
                            if (!sendParts(listOf(route), parts)) break
                            repairBudget -= parts.cardinality()
                            if (awaitFeedback(1_500L) is AttachmentWire.Control.Received) break
                        }
                    }
                    // Старый получатель не умеет missing-v2: после полного круга досылаем файл целиком.
                    if (!delivered() && !rejected && !sawMissing && !legacyRetried && mayContinue() && routes.isNotEmpty()) {
                        legacyRetried = true
                        sendParts(listOf(routes.first()))
                        awaitFeedback(1_500L)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The local copy stays available in the bubble even if the transfer failed.
        } finally {
            if (pending != null) {
                outgoingAttachments.remove(manifest.id, pending)
                pending.feedback.close()
            }
            store.updateAttachmentSend(message.id, progress, if (broadcastAccepted) "SENT" else "FAILED")
            if (delivered() || broadcastAccepted) store.forgetAttachmentTransfer(manifest.id, true)
            else store.recordAttachmentTransfer(state.copy(parts = sentParts))
        }
        if (pending != null && !delivered()) {
            reportAttachmentNotice(when {
                rejected -> "Получатель не смог проверить или сохранить вложение."
                completeAttempts > 0 -> "Не получено подтверждение сохранения файла. Убедитесь, что у собеседника обновлено приложение, и отправьте файл ещё раз."
                else -> "Не удалось передать файл. Проверьте соединение и попробуйте ещё раз."
            })
        }
    }

    /**
     * Поднять незавершённые отправки после перезапуска или смены транспорта. Состояние на диске
     * сверяется с сообщением и реальным файлом: подменённый id/sha256 не восстанавливается.
     */
    private suspend fun resumeOutgoingAttachments() {
        synchronized(attachmentResumeLock) {
            if (attachmentResumeRunning) return
            attachmentResumeRunning = true
        }
        try {
            // Статус транспорта приходит из потока асинхронно; не начинаем досылку без маршрута.
            var waited = 0
            while (transports.isNotEmpty() && transports.none { statusById[it.name]?.available == true } && waited < 3_000) {
                delay(50)
                waited += 50
            }
            for (state in store.outgoingAttachmentTransfers()) {
                if (transports.isEmpty() || !currentCoroutineContext().isActive) break
                val message = store.findMessage("file-${state.id}") ?: continue
                val attachment = message.attachment ?: continue
                if (!message.outgoing || message.deleted || message.delivery == "DELIVERED" ||
                    attachment.id != state.id || attachment.sha256 != state.sha256 ||
                    attachment.localPath != state.localPath || outgoingAttachments.containsKey(state.id)) continue
                val file = File(state.localPath)
                if (!file.isFile || file.length() !in 1L..AttachmentWire.MAX_BYTES.toLong()) continue
                val sha = withContext(Dispatchers.IO) { file.inputStream().use(AttachmentWire::sha256) }
                if (sha != state.sha256) continue
                val manifest = runCatching {
                    AttachmentWire.v2Manifest(state.id, attachment.name, attachment.mime, file.length().toInt(), sha)
                }.getOrNull() ?: continue
                if (manifest.total != state.total) continue
                val policy = sendPolicy(state.conversationId) ?: continue
                sendStoredAttachment(message, file, manifest, policy, resume = state)
            }
        } finally {
            synchronized(attachmentResumeLock) { attachmentResumeRunning = false }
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
        store.addReaction(message.id, ChatReaction(effectiveEmoji, self.publicKeyHex), remove = mine != null)
        val peer = message.conversationId.takeUnless { it == "general" }.orEmpty()
        // Отправитель знает файл как file-<nonce>, получатель как file-<хэш>: шлём общий id.
        val target = message.replyReference()
        if (target != message.id) store.putMessageAlias(target, message.id)
        val inner = FieldCodec.encode(listOf(target, effectiveEmoji, if (mine != null) "1" else "0"))
        signedFrame("REACTION", policy.seal(inner), peer)?.let { dispatchSigned(it) }
        recompute()
    }

    // ------------------------------------------------------------------
    // Личные чаты и ключи
    // ------------------------------------------------------------------

    fun openConversation(id: String) {
        val safeId = id.lowercase().takeIf { it in rooms.keys || validPeerKey(it) } ?: "general"
        if (validPeerKey(safeId)) synchronized(keyLock) { storedKey(safeId) }
        _activeConversationId.value = safeId
        markReadInStore(safeId)
        if (safeId != "general" || settings.state.value.communityJoined) {
            ChatNotifications.dismiss(getApplication<Application>(), safeId)
        }
        requestKeyCheck(safeId)
        syncActiveRoomMetadata(safeId)
        recompute()
    }

    /** Пометить активную беседу прочитанной: разделитель и бейдж берут счётчик из этой же отметки. */
    fun markActiveConversationRead() {
        val id = _activeConversationId.value
        val safeId = id.lowercase().takeIf { it in rooms.keys || validPeerKey(it) } ?: "general"
        markReadInStore(safeId)
        recompute()
    }

    /** Отметка прочитанного пишется в хранилище теми же данными, что и при открытии беседы. */
    private fun markReadInStore(id: String) {
        if (id == "general" && !settings.state.value.communityJoined) return
        val peer = store.peers.value.firstOrNull { it.publicKeyHex == id }
        store.markConversationRead(id, peer?.displayName.orEmpty(), peer?.cryptoId.orEmpty())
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
        roomHistoryRequest = if (rooms.containsKey(id)) id to ChatProtocol.newId() else null
        val token = roomHistoryRequest?.second ?: return
        roomMetadataSyncJob = if (!rooms.containsKey(id)) null else viewModelScope.launch(Dispatchers.IO) {
            // Короткий начальный burst, дальше редкие фоновые повторы, пока комната открыта.
            val steps = longArrayOf(1_000L, 3_000L, 8_000L, 15_000L, 30_000L, ROOM_HISTORY_RETRY_MS)
            var attempt = 0
            while (isActive) {
                val room = rooms[id] ?: break
                if (transports.isNotEmpty()) {
                    signedFrame("ROOM_MSG", room.sealMetadataQuery(self.publicKeyHex))?.let { dispatchSigned(it) }
                    val known = store.messages.value.asReversed().asSequence().filter { it.conversationId == id }
                        .map { it.id }.filter(ConversationKeySync::validNonce)
                        .take(ProtectedRoom.HISTORY_KNOWN_LIMIT).joinToString("\n")
                    signedFrame(ProtectedRoom.HISTORY_TYPE, room.sealHistory(self.publicKeyHex, "", token, known))?.let { dispatchSigned(it) }
                }
                delay(steps[minOf(attempt, steps.lastIndex)])
                if (attempt < steps.lastIndex) attempt++
            }
        }
    }

    private fun handleRoomHistory(frame: ChatFrame, sender: String, now: Long) {
        if (frame.timestampMs !in now - 60_000L..now + AutoConfig.MAX_FUTURE_SKEW_MS) return
        val (id, payload) = FieldCodec.decode(frame.text, 2) ?: return
        val room = rooms[id] ?: return
        val (token, wires) = room.openHistory(sender, frame.toKeyHex, payload) ?: return
        if (frame.toKeyHex.isEmpty()) {
            if (!allowPeerRequest(roomHistoryReplies, "$id:$sender", SystemClock.elapsedRealtime(), 30_000L)) return
            val known = wires.lineSequence().toHashSet()
            val messages = store.messages.value.asReversed().asSequence().filter {
                it.conversationId == id && !it.deleted && (it.wire.isNotEmpty() || it.revisionWire.isNotEmpty()) &&
                    it.timestampMs >= now - ROOM_HISTORY_WINDOW_MS
            }.take(ROOM_HISTORY_LIMIT)
            val batch = ArrayList<String>()
            var batchSize = 0
            fun flush() {
                if (batch.isEmpty()) return
                val body = room.sealHistory(self.publicKeyHex, sender, token, batch.joinToString("\n"))
                signedFrame(ProtectedRoom.HISTORY_TYPE, body, sender)?.let { dispatchSigned(it) }
                batch.clear()
                batchSize = 0
            }
            for (message in messages) {
                for (wire in listOf(message.wire.takeUnless { message.deleted || message.id in known }.orEmpty(), message.revisionWire)) {
                    if (wire.isEmpty() || wire.length > ProtectedRoom.HISTORY_WIRE_LIMIT) continue
                    if (batchSize + wire.length + 1 > ProtectedRoom.HISTORY_WIRE_LIMIT) flush()
                    batch += wire
                    batchSize += wire.length + 1
                }
            }
            flush()
            return
        }
        if (roomHistoryRequest != (id to token)) return
        val accepted = ArrayList<ChatMessage>()
        val edits = ArrayList<ChatFrame>()
        for (wire in wires.lineSequence().take(ROOM_HISTORY_LIMIT * 2)) {
            val original = ChatProtocol.decode(wire, AutoConfig.ROOM_ID) ?: continue
            // Историю комнаты может вернуть любой участник: подпись и ключ комнаты
            // подтверждают настоящего автора сообщения, а не отправителя HISTORY.
            if (original.fromKeyHex == self.publicKeyHex || original.toKeyHex.isNotEmpty() ||
                original.timestampMs !in now - ROOM_HISTORY_WINDOW_MS..now + AutoConfig.MAX_FUTURE_SKEW_MS) continue
            val (originalRoom, encrypted) = FieldCodec.decode(original.text, 2) ?: continue
            if (original.type == "ROOM_MSG") {
                if (originalRoom != id || store.findMessage(original.id) != null || !ChatProtocol.verify(original)) continue
                // Сообщение запечатано его настоящим автором, а не участником, вернувшим HISTORY.
                val author = original.fromKeyHex
                val body = room.openMessage(author, encrypted)?.takeUnless { it.target == original.id } ?: continue
                accepted += ChatMessage(original.id, author, AutoConfig.cryptoIdFor(author), AutoConfig.roleFor(author),
                    body.text, original.timestampMs, outgoing = false, delivery = "SYNCED", conversationId = id,
                    replyToId = body.target, wire = wire)
            } else if (original.type in setOf("MSG_EDIT", "MSG_DELETE") && originalRoom == id && ChatProtocol.verify(original)) {
                edits += original
            }
        }
        if (roomHistoryRequest != (id to token) || !rooms.containsKey(id)) return
        store.addSyncedMessages(accepted).forEach(::applyEarlyMutation)
        edits.forEach { handleMutation(it, sender) }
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
                if (changes.isNotEmpty() && allowPeerRequest(roomMetadataReplies, "${room.id}:$sender", SystemClock.elapsedRealtime(), 2_000L)) {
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

    fun sendRoomText(id: String, text: String): Boolean = sendRoomText(id, text, "")

    private fun sendRoomText(id: String, text: String, target: String): Boolean {
        val room = rooms[id] ?: return false
        val body = text.trim()
        if (body.isEmpty() || body.length > AutoConfig.MAX_MESSAGE_CHARS || ProtectedRoom.INVITE_PREFIX in body || ContactInvitation.PREFIX in body) return false
        val payload = if (target.isEmpty()) room.seal(self.publicKeyHex, body)
            else room.sealReply(self.publicKeyHex, ReplyPayload(body, target))
        val frame = signedFrame("ROOM_MSG", payload) ?: return false
        val hasTransport = transports.isNotEmpty()
        if (!store.recordOutgoing(ChatMessage(frame.id, self.publicKeyHex, self.cryptoId, self.role, body, frame.timestampMs,
                outgoing = true, delivery = if (hasTransport) "SENDING" else "LOCAL", conversationId = id, replyToId = target,
                wire = ChatProtocol.encode(frame)))) return false
        if (hasTransport) dispatchSigned(frame) { sent -> store.updateDelivery(frame.id, if (sent) "SENT" else "FAILED") }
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
        val hasMessage = synchronized(earlyMutations) {
            if (store.findMessage(id) != null) return@synchronized true
            val index = Triple(id, chat, author)
            val old = earlyMutations[index]
            if (old == null || (old.text != null && old.frame.timestampMs <= frame.timestampMs)) {
                if (earlyMutations.size >= 96 && old == null) earlyMutations.remove(earlyMutations.keys.first())
                earlyMutations[index] = change
            }
            false
        }
        if (hasMessage) applyMutation(change)
    }

    private fun applyMutation(change: Mutation) {
        store.changeMessage(change.id, change.author, change.chat, change.frame.timestampMs, ChatProtocol.encode(change.frame), change.text)
    }

    private fun applyEarlyMutation(message: ChatMessage) {
        synchronized(earlyMutations) { earlyMutations.remove(Triple(message.id, message.conversationId, message.authorKeyHex)) }
            ?.let(::applyMutation)
    }

    fun sendPrivateText(peerKeyHex: String, text: String): Boolean = sendPrivateText(peerKeyHex, text, "")

    private fun sendPrivateText(peerKeyHex: String, text: String, target: String): Boolean {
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
        val payload = if (target.isEmpty()) FieldCodec.encode(listOf(self.publicKeyHex, body)) else ReplyPayload(body, target).encode(self.publicKeyHex)
        val frame = signedFrame(if (target.isEmpty()) "MSG" else ReplyPayload.TYPE, policy.seal(payload), peerKeyHex) ?: return false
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
            wire = ChatProtocol.encode(frame),
            replyToId = target,
        )
        if (!store.recordOutgoing(message)) return false
        viewModelScope.launch(Dispatchers.IO) { flushPrivateOutbox(peerKeyHex) }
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
            if (frame == null || !isTextFrame(frame.type) || frame.toKeyHex != dest || frame.id != msg.id || frame.fromKeyHex != self.publicKeyHex) {
                store.updateDelivery(msg.id, "FAILED")
                continue
            }
            val opened = if (policy.key != null) ConversationCipher.open(frame.text, policy.key) else ChatContentCipher.open(frame.text)
            if (opened == null) { store.updateDelivery(msg.id, "KEY_CHANGED"); continue }
            dispatchSigned(frame) { accepted ->
                store.updateDelivery(msg.id, if (accepted) PrivateOutbox.WAIT_ACK else PrivateOutbox.QUEUED)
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
        val backup = File(keysDir, "$peer.key.bak")
        val loaded = readKeyBytes(file)?.let(::StoredKey)
            ?: readKeyBytes(backup)?.let { restored ->
                // Основной файл пропал или порвался: валидная копия восстанавливает проверку шифрования.
                if (persistKey(peer, restored)) StoredKey(restored) else null
            }
            ?: if (file.exists() || backup.exists()) StoredKey(null) else null
        keys[peer] = loaded
        return loaded
    }

    private fun readKeyBytes(file: File): ByteArray? = try {
        if (!file.isFile) null else file.bufferedReader(Charsets.UTF_8).use { reader ->
            val chars = CharArray(128)
            val count = reader.read(chars)
            if (count <= 0 || reader.read() != -1) null else ConversationCipher.importKey(String(chars, 0, count))
        }
    } catch (_: Exception) {
        null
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

    private fun warmConversationKeys(conversations: List<ChatConversation>) = synchronized(keyLock) {
        for (conversation in conversations) if (validPeerKey(conversation.id)) storedKey(conversation.id)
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
        val now = SystemClock.elapsedRealtime()
        val (token, alternate) = synchronized(keyLock) {
            val sync = storedKey(peer)?.sync ?: return@synchronized null
            sync.poll(now, eager)?.let { it to sync.needsAlternateRoute(now) }
        } ?: return
        signedFrame(ConversationKeySync.QUERY, token, peer)?.let { frame ->
            dispatchSigned(frame)
            if (alternate) tryViaPeers(frame)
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
                val stored = if (peer in keys || File(keysDir, "$peer.key").exists() ||
                    File(keysDir, "$peer.key.bak").exists()) storedKey(peer) else null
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
            if (accepted) {
                recompute()
                flushPrivateOutbox(peer, routeImproved = true)
                viewModelScope.launch(Dispatchers.IO) { resumeOutgoingAttachments() }
            }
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
                if (isTextFrame(forwarded.inner.type)) withContext(Dispatchers.IO) {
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
        if (transports.isEmpty()) return
        if (toKeyHex.isEmpty() && !settings.state.value.communityJoined) return
        val now = System.currentTimeMillis()
        if (toKeyHex.isEmpty()) {
            val previous = lastHistoryRequestAtMs.get()
            if (now - previous < HISTORY_PERIOD_MS || !lastHistoryRequestAtMs.compareAndSet(previous, now)) return
        } else if (!allowPeerRequest(historyRequestedFrom, toKeyHex, now, HISTORY_PERIOD_MS)) return
        val requestId = ChatProtocol.newId()
        val frame = signedFrame(
            "HISTORY_REQ",
            ChatContentCipher.seal(
                FieldCodec.encode(listOf(requestId, (now - HISTORY_WINDOW_MS).toString(), HISTORY_LIMIT.toString()))
            ), toKeyHex
        ) ?: return
        dispatchSigned(frame)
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
                ), toKeyHex
            ) ?: continue
            dispatchSigned(frame)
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

    /** Голоса нужны только для недавних/conflicting версий; без капа они растут бесконечно. */
    private fun rememberHistoryVote(id: String, hash: String, voter: String) = synchronized(historyVotes) {
        if (historyVotes.size >= MAX_HISTORY_VOTE_IDS && !historyVotes.containsKey(id)) {
            historyVotes.remove(historyVotes.keys.first())
        }
        val byHash = historyVotes.computeIfAbsent(id) { ConcurrentHashMap() }
        if (byHash.size >= MAX_HISTORY_VOTE_HASHES && !byHash.containsKey(hash)) {
            byHash.remove(byHash.keys.first())
        }
        val voters = byHash.computeIfAbsent(hash) { Collections.newSetFromMap(ConcurrentHashMap()) }
        if (voters.size >= MAX_HISTORY_VOTE_VOTERS && voter !in voters) voters.remove(voters.first())
        voters.add(voter)
    }

    private suspend fun processHistoryBatch(fromKeyHex: String, text: String) {
        val fields = FieldCodec.decode(ChatContentCipher.open(text) ?: text, 4) ?: return
        val batchIndex = fields[1].toIntOrNull() ?: return
        val batchTotal = fields[2].toIntOrNull() ?: return
        if (batchTotal <= 0 || batchIndex !in 0 until batchTotal) return
        val raw = runCatching {
            String(Base64.getDecoder().decode(fields[3]), Charsets.UTF_8)
        }.getOrNull() ?: return
        val accepted = ArrayList<ChatMessage>(HISTORY_BATCH_SIZE)
        fun flush() {
            if (accepted.isEmpty()) return
            store.addSyncedMessages(accepted).forEach(::applyEarlyMutation)
            accepted.clear()
        }
        val context = currentCoroutineContext()
        for (wire in raw.lineSequence()) {
            context.ensureActive()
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
            if (frame.type == "MSG_EDIT" || frame.type == "MSG_DELETE") {
                flush()
                handleMutation(frame, author)
                continue
            }
            if (!isTextFrame(frame.type)) continue
            val messageBody = openMessageBody(frame, author) ?: continue
            val hash = AutoConfig.sha256Hex(wire)
            rememberHistoryVote(frame.id, hash, fromKeyHex)
            val local = store.findMessage(frame.id)
            if (local != null) {
                // Разные версии одного id: пока не наберём большинство, локальный текст не трогаем.
                if (local.wire == wire || local.wire.isEmpty()) continue
                val votes = synchronized(historyVotes) {
                    historyVotes[frame.id]?.get(hash)?.size ?: 0
                }
                if (isPrivate || votes < 2) continue
            }
            accepted += ChatMessage(
                id = frame.id,
                authorKeyHex = frame.fromKeyHex,
                authorCryptoId = AutoConfig.cryptoIdFor(frame.fromKeyHex),
                authorRole = AutoConfig.roleFor(frame.fromKeyHex),
                text = messageBody.text,
                timestampMs = frame.timestampMs,
                outgoing = false,
                delivery = "SYNCED",
                conversationId = if (isPrivate) author else "general",
                wire = wire,
                replyToId = messageBody.target,
            )
        }
        context.ensureActive()
        flush()
    }

    // ------------------------------------------------------------------
    // Приём кадров
    // ------------------------------------------------------------------

    private suspend fun handleIncoming(incoming: IncomingFrame, viaRelay: String? = null) {
        val frame = incoming.frame
        if (frame.type == ContactInvitation.QR) return // код предназначен только для обмена вне транспорта
        if (frame.room != AutoConfig.ROOM_ID) return
        if (frame.toKeyHex.isNotEmpty() && !frame.toKeyHex.equals(self.publicKeyHex, ignoreCase = true)) return
        if ((frame.type == "ROOM_MSG" || frame.type == ProtectedRoom.HISTORY_TYPE) && rooms.isEmpty()) return
        val nowCheck = System.currentTimeMillis()
        if (frame.timestampMs > nowCheck + AutoConfig.MAX_FUTURE_SKEW_MS ||
            frame.timestampMs < nowCheck - AutoConfig.MAX_PAST_SKEW_MS
        ) return

        val key = frame.fromKeyHex.trim().lowercase()
        if (key.isEmpty() || key == self.publicKeyHex) return
        if (!withContext(Dispatchers.Default) { ChatProtocol.verify(frame) }) return
        if (frame.type == ForwardedFrame.TYPE) {
            handleForwarded(incoming)
            return
        }
        if (frame.type == CallSignal.TYPE) {
            if (callController.isInitialized() && CallSignal.validTime(frame.timestampMs, nowCheck)) {
                val signal = CallSignal.open(frame, ::callKey) ?: return
                withContext(Dispatchers.Main.immediate) { calls.receive(key, signal) }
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
                val messageBody = room.openMessage(key, payload)?.takeUnless { it.target == frame.id } ?: return
                val message = ChatMessage(frame.id, key, peer.cryptoId, peer.role, messageBody.text, frame.timestampMs,
                    outgoing = false, delivery = "RECEIVED", conversationId = id, replyToId = messageBody.target,
                    wire = ChatProtocol.encode(frame))
                if (store.recordIncoming(message, peer)) {
                    applyEarlyMutation(message)
                    notifyIncoming(message, peer)
                }
            }
            ProtectedRoom.HISTORY_TYPE -> handleRoomHistory(frame, key, now)
            "MSG", ReplyPayload.TYPE -> {
                val isPrivate = frame.toKeyHex.equals(self.publicKeyHex, ignoreCase = true)
                if (!isPrivate && !settings.state.value.communityJoined) return
                val conversationId = if (isPrivate) key else "general"
                val messageBody = openMessageBody(frame, key) ?: return
                val message = ChatMessage(
                    id = frame.id,
                    authorKeyHex = key,
                    authorCryptoId = AutoConfig.cryptoIdFor(key),
                    authorRole = AutoConfig.roleFor(key),
                    text = messageBody.text,
                    timestampMs = frame.timestampMs,
                    outgoing = false,
                    delivery = "RECEIVED",
                    conversationId = conversationId,
                    wire = ChatProtocol.encode(frame),
                    replyToId = messageBody.target,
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

    private fun openMessageBody(frame: ChatFrame, author: String): ReplyPayload? {
        val isPrivate = frame.toKeyHex.isNotEmpty()
        val opened = (if (frame.type == ReplyPayload.TYPE && !isPrivate) ChatContentCipher.open(frame.text)
            else openIncomingPayload(frame, author)) ?: return null
        if (frame.type == ReplyPayload.TYPE) return ReplyPayload.decode(opened, author)?.takeUnless { it.target == frame.id }
        val text = if (isPrivate) FieldCodec.decode(opened, 2)?.takeIf { it[0].equals(author, ignoreCase = true) }?.get(1)
            else opened
        return text?.takeIf { it.isNotBlank() && it.length <= AutoConfig.MAX_MESSAGE_CHARS }?.let { ReplyPayload(it) }
    }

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
        val chunk = AttachmentWire.decodePart(opened)
        if (chunk == null) {
            if (privateChat) handleAttachmentControl(fromKey, frame.toKeyHex.lowercase(), opened)
            return
        }
        val (wireId, name, mime, wireSize, index, total) = chunk
        val manifest = chunk.manifest
        val size = wireSize.toLong()
        val conversation = if (privateChat) fromKey else "general"
        val id = localAttachmentId(fromKey, frame.toKeyHex.lowercase(), wireId)
        val messageId = "file-$id"
        val existingMessage = store.findMessage(messageId)
        if (existingMessage?.deleted == true) return
        if (wireId != id) store.putMessageAlias("file-$wireId", messageId)
        val existing = existingMessage?.attachment
        if (existing != null) {
            if (existing.name != name || existing.mime != mime || existing.sizeBytes != size || existing.chunksTotal != total ||
                existing.sha256 != manifest.sha256) return
            if (existing.warning.isNotBlank()) {
                if (privateChat) rejectAttachment(fromKey, id, manifest.reference)
                return
            }
            if (existing.localPath.isNotBlank()) {
                if (privateChat && index == total - 1 && savedAttachmentExists(existing)) sendAttachmentReceipt(fromKey, id, manifest.reference)
                return
            }
        }

        val kind = if (size > MediaGuard.MAX_BYTES) AttachmentKind.FILE else MediaGuard.declaredKind(mime, name)
        fun incomingMessage(attachment: ChatAttachment) = ChatMessage(
            id = messageId, authorKeyHex = fromKey, authorCryptoId = peer.cryptoId, authorRole = peer.role,
            text = "", timestampMs = frame.timestampMs, outgoing = false, delivery = "RECEIVED",
            conversationId = conversation, attachment = attachment,
        )
        val attachment = ChatAttachment(id, name, mime, size, total, kind = kind, sha256 = manifest.sha256)
        val output = File(File(attachmentsDir, id), "payload")
        val stage = File(output.parentFile, "payload.part")

        fun recordResult(received: Int, path: String, warning: String): Boolean = if (existing == null) {
            store.recordIncoming(incomingMessage(attachment.copy(chunksReceived = received, localPath = path, warning = warning)), peer)
        } else store.recordAttachment(id, received, total, path, warning)

        fun fail(received: Int, warning: String) {
            recordResult(received, "", warning)
            if (privateChat) rejectAttachment(fromKey, id, manifest.reference)
        }

        val transfer = transferParts[id] ?: run {
            if (transferParts.size >= MAX_INCOMING_TRANSFERS || transferParts.values.count { it.peer == fromKey } >= 2 ||
                transferParts.values.sumOf { it.assembly.manifest.size.toLong() } + size > MAX_INCOMING_ATTACHMENT_BYTES ||
                !reserveAttachmentDisk(id, size)) {
                if (privateChat) rejectAttachment(fromKey, id, manifest.reference)
                return
            }
            val prepared = runCatching {
                val parent = checkNotNull(stage.parentFile)
                if (!parent.isDirectory && !parent.mkdirs()) throw IOException("attachment staging directory")
                RandomAccessFile(stage, "rw").use { it.setLength(size) }
            }.isSuccess
            if (!prepared) {
                stage.delete()
                stage.parentFile?.delete()
                releaseAttachmentDisk(id)
                fail(0, ATTACHMENT_STORAGE_WARNING)
                return
            }
            val created = IncomingTransfer(AttachmentWire.Assembly(stage, manifest), fromKey)
            transferParts[id] = created
            store.recordAttachmentTransfer(AttachmentTransferState(
                id = id, localPath = stage.absolutePath, sha256 = manifest.sha256, total = total,
                conversationId = conversation, outgoing = false,
            ))
            created
        }
        val assembly = transfer.assembly
        if (assembly.manifest != manifest) return
        val added = runCatching { assembly.add(chunk) }.getOrElse {
            discardAttachmentTransfer(id)
            fail(assembly.count, ATTACHMENT_STORAGE_WARNING)
            return
        }
        if (!added) return
        transfer.touched = SystemClock.elapsedRealtime()
        val received = assembly.count
        val percentChanged = assembly.complete || received == 1 || received * 100 / total != (received - 1) * 100 / total
        store.markAttachmentTransferPart(id, false, chunk.index, percentChanged)
        if (!assembly.complete) {
            if (existing == null) {
                if (!store.recordIncoming(incomingMessage(attachment.copy(chunksReceived = received)), peer)) {
                    discardAttachmentTransfer(id)
                    if (privateChat) rejectAttachment(fromKey, id, manifest.reference)
                }
            } else if (received * 100 / total != existing.chunksReceived * 100 / total) {
                store.recordAttachment(id, received, total, "", persist = false)
            }
            return
        }

        var committed = false
        try {
            if (!privateChat && !settings.state.value.communityJoined) return
            val warning = try {
                when {
                    !assembly.verify() -> "Проверка целостности файла не прошла. Попросите отправить его ещё раз."
                    kind != AttachmentKind.FILE && !MediaGuard.matchesDeclared(MediaGuard.inspectFile(stage), kind, mime, name) -> MEDIA_WARNING
                    size <= MediaGuard.MAX_BYTES && mime == "audio/mp4" &&
                        (!MediaGuard.isM4a(name, mime) || MediaGuard.inspectFile(stage, m4a = true) == null) -> MEDIA_WARNING
                    else -> {
                        RandomAccessFile(stage, "rw").use { it.fd.sync() }
                        if (stage.renameTo(output)) "" else ATTACHMENT_STORAGE_WARNING
                    }
                }
            } catch (_: Exception) {
                ATTACHMENT_STORAGE_WARNING
            }
            if (warning.isNotEmpty()) {
                fail(received, warning)
                return
            }
            val path = output.absolutePath
            val stored = recordResult(received, path, "")
            val completed = if (stored) store.findMessage(messageId)?.takeIf { it.attachment?.localPath == path } else null
            if (completed == null) {
                fail(received, ATTACHMENT_STORAGE_WARNING)
                return
            }
            committed = true
            if (privateChat) sendAttachmentReceipt(fromKey, id, manifest.reference)
            notifyIncoming(completed, peer)
        } finally {
            if (!committed) output.delete()
            discardAttachmentTransfer(id)
        }
    }

    private fun localAttachmentId(sender: String, recipient: String, wireId: String) =
        AutoConfig.sha256Hex("attachment:$sender:$recipient:$wireId").take(32)

    private fun savedAttachmentExists(attachment: ChatAttachment): Boolean = attachment.localPath.isNotEmpty() &&
        attachment.warning.isEmpty() && attachment.chunksReceived == attachment.chunksTotal &&
        File(attachment.localPath).let { it.isFile && it.length() == attachment.sizeBytes }

    private fun handleAttachmentControl(fromKey: String, recipient: String, opened: String) {
        when (val control = AttachmentWire.decodeControl(opened)) {
            null -> AttachmentWire.receiptId(opened)?.let {
                store.updateAttachmentSend("file-$it", 0, "DELIVERED", confirmedBy = fromKey)
            }
            is AttachmentWire.Control.Received -> if (store.updateAttachmentSend("file-${control.ref.id}", 0, "DELIVERED",
                    confirmedBy = fromKey, confirmedDigest = control.ref.sha256)) {
                outgoingAttachments[control.ref.id]?.let { pending ->
                    pending.received = true
                    pending.feedback.trySend(control)
                }
            }
            is AttachmentWire.Control.Missing, is AttachmentWire.Control.Rejected -> {
                val pending = outgoingAttachments[control.ref.id] ?: return
                if (pending.peer == fromKey && pending.digest == control.ref.sha256 &&
                    (control !is AttachmentWire.Control.Missing || control.parts.length() <= pending.total)) {
                    pending.feedback.trySend(control)
                }
            }
            is AttachmentWire.Control.Check -> {
                val id = localAttachmentId(fromKey, recipient, control.ref.id)
                val existing = store.findMessage("file-$id")?.takeUnless { it.deleted }?.attachment ?: return
                if (existing.sha256 != control.ref.sha256) return
                when {
                    savedAttachmentExists(existing) -> sendAttachmentReceipt(fromKey, id, control.ref)
                    else -> {
                        // Живая сборка потеряна при перезапуске — отвечаем по сохранённым битам,
                        // но только если id, хэш и число частей совпадают с запросом.
                        val missing = transferParts[id]?.assembly?.takeIf { it.manifest.reference == control.ref }?.missing()
                            ?: store.attachmentTransfer(id, outgoing = false)?.let { saved ->
                                val expectedChat = if (recipient.isEmpty()) "general" else fromKey
                                if (saved.sha256 != control.ref.sha256 || saved.total != existing.chunksTotal ||
                                    saved.total <= 0 || saved.conversationId != expectedChat) null else BitSet(saved.total).apply {
                                    set(0, saved.total)
                                    andNot(saved.parts)
                                }
                            }
                        if (missing == null || missing.isEmpty) {
                            // Нечего досылать — только теперь отказ, как у старых клиентов.
                            if (existing.warning.isNotEmpty()) rejectAttachment(fromKey, id, control.ref)
                            return
                        }
                        val payload = AttachmentWire.encodeControl(AttachmentWire.Control.Missing(control.ref, missing))
                        sendAttachmentReply(fromKey, "parts:$id", payload)
                    }
                }
            }
        }
    }

    private fun sendAttachmentReceipt(peer: String, localId: String, ref: AttachmentWire.Reference) =
        sendAttachmentReply(peer, "ack:$localId", if (ref.sha256.isEmpty()) AttachmentWire.receipt(ref.id)
        else AttachmentWire.encodeControl(AttachmentWire.Control.Received(ref)))

    private fun rejectAttachment(peer: String, localId: String, ref: AttachmentWire.Reference) {
        if (ref.sha256.isNotEmpty()) sendAttachmentReply(peer, "reject:$localId",
            AttachmentWire.encodeControl(AttachmentWire.Control.Rejected(ref)))
    }

    private fun sendAttachmentReply(peer: String, limitKey: String, payload: String) {
        if (!allowPeerRequest(attachmentReceipts, limitKey, SystemClock.elapsedRealtime(), 1_000L)) return
        val key = synchronized(keyLock) { storedKey(peer) }
        if (key != null && key.bytes == null) return
        val sealed = runCatching { SendPolicy(key?.bytes).seal(payload) }.getOrNull() ?: return
        signedFrame("FILE", sealed, peer)?.let { reply ->
            viewModelScope.launch(Dispatchers.IO) {
                if (!attachmentReplies.tryAcquire()) return@launch
                try {
                    supervisorScope { transports.map { async { sendAttachmentFrame(it, reply) } }.awaitAll() }
                } finally {
                    attachmentReplies.release()
                }
            }
        }
    }

    private fun reserveAttachmentDisk(id: String, size: Long): Boolean = synchronized(attachmentDiskLock) {
        if (!attachmentsDir.isDirectory && !attachmentsDir.mkdirs()) return@synchronized false
        val directories = attachmentsDir.listFiles() ?: return@synchronized false
        val used = directories.sumOf { File(it, "payload").length() }
        val previous = attachmentDiskReservations[id]
        val reserved = attachmentDiskReservations.values.sum() - (previous ?: 0)
        if ((previous == null && directories.size >= MAX_ATTACHMENT_DIRECTORIES) || used + reserved + size > MAX_ATTACHMENT_DISK_BYTES ||
            attachmentsDir.usableSpace < size - (previous ?: 0) + reserved + ATTACHMENT_DISK_HEADROOM) return@synchronized false
        attachmentDiskReservations[id] = size
        true
    }

    private fun releaseAttachmentDisk(id: String) = synchronized(attachmentDiskLock) { attachmentDiskReservations.remove(id) }

    private fun discardAttachmentTransfer(id: String) {
        val stage = transferParts.remove(id)?.assembly?.file ?: return
        stage.delete()
        stage.parentFile?.delete()
        releaseAttachmentDisk(id)
        store.forgetAttachmentTransfer(id, outgoing = false)
    }

    private fun startAttachmentMaintenance() = viewModelScope.launch(fileIO) {
        store.messages.value.filter { message ->
            !message.outgoing && message.id.startsWith("file-") && message.attachment?.let {
                message.id == "file-${it.id}" && it.localPath.isEmpty() && it.chunksTotal > 0 && it.warning.isEmpty() && it.id !in transferParts
            } == true
        }.forEach { message -> message.attachment?.let {
            store.recordAttachment(it.id, it.chunksReceived, it.chunksTotal, "", ATTACHMENT_INCOMPLETE_WARNING)
        } }
        while (isActive) {
            val now = SystemClock.elapsedRealtime()
            // После перезапуска живой сборки нет, но сохранённые биты нужны для ответа на Check.
            // Очень старые записи больше не актуальны и мешают новым передачам с тем же id.
            store.incomingAttachmentTransfers().forEach { saved ->
                if (saved.id !in transferParts &&
                    System.currentTimeMillis() - saved.startedAtMs > ATTACHMENT_IDLE_TIMEOUT_MS) {
                    store.recordAttachment(saved.id, saved.parts.cardinality(), saved.total, "", ATTACHMENT_INCOMPLETE_WARNING)
                    store.forgetAttachmentTransfer(saved.id, outgoing = false)
                }
            }
            transferParts.filterValues { now - it.touched > ATTACHMENT_STALLED_MS }.forEach { (id, transfer) ->
                store.recordAttachment(id, transfer.assembly.count, transfer.assembly.manifest.total, "", ATTACHMENT_INCOMPLETE_WARNING)
                discardAttachmentTransfer(id)
            }
            // A killed process may leave staging files. Retain any payload still linked from chat history.
            synchronized(attachmentDiskLock) {
                val cutoff = System.currentTimeMillis() - ATTACHMENT_IDLE_TIMEOUT_MS
                val livePaths = store.messages.value.mapNotNull { it.attachment?.localPath }.toHashSet()
                attachmentsDir.listFiles()?.forEach { dir ->
                    if (dir.name !in attachmentDiskReservations && ConversationKeySync.validNonce(dir.name)) {
                        val stage = File(dir, "payload.part")
                        if (stage.isFile && stage.lastModified() < cutoff) stage.delete()
                        val payload = File(dir, "payload")
                        if (payload.isFile && payload.lastModified() < cutoff && payload.absolutePath !in livePaths) payload.delete()
                        dir.delete() // Non-empty directories are left intact.
                    }
                }
            }
            delay(60_000)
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

    private fun activePeers(now: Long, known: List<ChatPeer> = store.snapshots.value.peers,
                            current: TransportSession = session): List<ChatPeer> =
        if (current.transports.isEmpty()) listOf(self) else known.filter {
            it.isSelf || (it.lastSeenAtMs >= current.presenceSince && now - it.lastSeenAtMs <= AutoConfig.PEER_TIMEOUT_MS)
        }

    private fun recompute(refreshUptime: Boolean = false) = synchronized(uiStateLock) {
        val now = System.currentTimeMillis()
        val snapshot = store.snapshots.value
        val counters = snapshot.counters
        val previous = _uiState.value
        val communityJoined = settings.state.value.communityJoined
        val activeId = _activeConversationId.value
        val currentProfile = profile
        val current = session
        val attached = current.transports.isNotEmpty()
        val online = activePeers(now, snapshot.peers, current)
        val onlineCount = online.count { !it.isSelf }
        val statuses = current.transports.map { statusById[it.name] ?: TransportStatus(it.name, false, "Нет статуса") }
        val availableCount = statuses.count { it.available }
        val hasRemotePeers = onlineCount > 0
        val roundNow = SystemClock.elapsedRealtime()
        val probing = statuses.any { it.probing } || roundNow - pollStartedAt in 0..8_000L
        val external = statuses.any { it.available && it.name != "LAN" }
        val label = when {
            !attached -> "Подключение…"
            hasRemotePeers && !external && statuses.any { it.name == "LAN" && it.available } -> "Локальная сеть"
            hasRemotePeers -> "В сети"
            probing || (roundNow - current.connectedSince < 22_000L && !external) -> "Подключение…"
            availableCount == 0 -> "Нет соединения"
            !hasRemotePeers -> "Ожидание пиров"
            else -> "В сети"
        }
        val messages = if (displayedHistory === snapshot.messages && previous.activeConversationId == activeId &&
            previous.communityJoined == communityJoined) previous.messages else {
            displayedHistory = snapshot.messages
            if (!communityJoined && activeId == "general") emptyList()
            else snapshot.messages.filter { it.conversationId == activeId }
        }
        if (indexedSummaries !== snapshot.conversations) {
            indexedSummaries = snapshot.conversations
            summariesById = snapshot.conversations.associateBy { it.id }
        }
        val conversations = synchronized(keyLock) {
            snapshot.conversations.asSequence()
                .filter { it.id != self.publicKeyHex && !it.id.startsWith("room-") && (communityJoined || it.id != "general") }
                .map { summary ->
                    val stored = keys[summary.id]
                    val status = if (stored == null) ConversationSecurity.NO_KEY
                        else stored.sync?.status(roundNow) ?: ConversationSecurity.LOCAL_KEY_ERROR
                    if (status == summary.security) summary else summary.copy(security = status)
                }.toMutableList()
        }
        for (room in rooms.values) {
            val summary = summariesById[room.id] ?: ChatConversation(room.id, ChatType.ROOM)
            conversations += summary.copy(type = ChatType.ROOM, displayName = room.name, peerKeyHex = "", avatarBase64 = room.avatarBase64)
        }
        _uiState.value = ChatUiState(
            self = self.copy(
                displayName = currentProfile.displayName,
                statusText = currentProfile.statusText,
                avatarBase64 = currentProfile.avatarBase64,
                profileVersion = currentProfile.version
            ),
            messages = messages,
            onlinePeers = if (previous.onlinePeers == online) previous.onlinePeers else online,
            onlineCount = onlineCount,
            transports = statuses,
            connectionLabel = label,
            sentCount = counters.sent,
            receivedCount = counters.received,
            uptimeMs = if (refreshUptime) maxOf(0L, now - counters.startedAtMs) else previous.uptimeMs,
            statusText = if (!attached) {
                "Авто-конфигурация…"
            } else {
                "Активные транспорты: $availableCount/${statuses.size} • онлайн: $onlineCount"
            },
            peerCount = snapshot.peers.size,
            me = currentProfile,
            conversations = if (previous.conversations == conversations) previous.conversations else conversations,
            activeConversationId = activeId,
            knownPeers = snapshot.peers,
            attachmentNotice = attachmentNotice,
            peerLatencies = probes.snapshot(roundNow),
            pollingPeers = probing,
            qrRepairPeer = repairOffer?.second,
            communityJoined = communityJoined,
        )
    }

    fun clearHistory() {
        store.clearMessages()
        recompute()
    }

    override fun onCleared() {
        if (callController.isInitialized()) calls.foreground(false)
        transportTransition?.cancel()
        if (_startup.value == ChatStartup.READY) detachTransportSession(storeToClose = store)
        else startupJob?.let { queueShutdown(it, emptyList(), null) }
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
        // The native core is process-wide. Teardown survives ViewModel cancellation, and
        // a replacement ViewModel must not reopen the core/store before its predecessor stops.
        val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val shutdownLock = Any()
        var shutdownTail: Job? = null

        fun pendingShutdown(): Job? = synchronized(shutdownLock) { shutdownTail?.takeUnless { it.isCompleted } }

        fun queueShutdown(oldJob: Job?, old: List<ChatTransport>, storeToClose: ChatStore?) {
            synchronized(shutdownLock) {
                val predecessor = shutdownTail
                shutdownTail = shutdownScope.launch {
                    predecessor?.join()
                    // Closing sockets can be what unblocks a canceled sender/receiver.
                    old.forEach { runCatching { it.stop() } }
                    oldJob?.join()
                    storeToClose?.close()
                }
            }
        }

        const val TICK_MS = 4_000L
        const val HELLO_REPLY_COOLDOWN_MS = 60_000L
        const val HISTORY_PERIOD_MS = 120_000L
        const val HISTORY_RESPOND_COOLDOWN_MS = 60_000L
        const val HISTORY_WINDOW_MS = 30L * 24 * 60 * 60 * 1000
        const val HISTORY_LIMIT = 200
        const val ROOM_HISTORY_LIMIT = 16
        const val ROOM_HISTORY_WINDOW_MS = 24 * 60 * 60_000L
        const val HISTORY_BATCH_SIZE = 8
        const val HISTORY_BATCH_WIRE_BYTES = 16_000
        const val ROOM_HISTORY_RETRY_MS = 60_000L
        const val MAX_HISTORY_VOTE_IDS = 512
        const val MAX_HISTORY_VOTE_HASHES = 16
        const val MAX_HISTORY_VOTE_VOTERS = 64
        const val MAX_INCOMING_TRANSFERS = 8
        const val MAX_INCOMING_ATTACHMENT_BYTES = 256L * 1024 * 1024
        const val MAX_ATTACHMENT_DISK_BYTES = 512L * 1024 * 1024
        const val ATTACHMENT_DISK_HEADROOM = 16L * 1024 * 1024
        const val ATTACHMENT_RESERVATION_STEP = 4L * 1024 * 1024
        const val MAX_ATTACHMENT_DIRECTORIES = 512
        const val ATTACHMENT_IDLE_TIMEOUT_MS = 15L * 60_000
        const val ATTACHMENT_STALLED_MS = 2L * 60_000
        const val ATTACHMENT_ACK_WAIT_MS = 6_000L
        const val ATTACHMENT_STORAGE_WARNING = "Не удалось сохранить вложение: проверьте свободное место и лимит хранилища файлов."
        const val ATTACHMENT_INCOMPLETE_WARNING = "Получены не все части файла. Попросите отправить его ещё раз."
        const val MEDIA_WARNING = "Вложение заблокировано: формат не поддерживается, не совпадает с содержимым или файл повреждён. Поддерживаются JPEG, PNG, MP4 и M4A."
        const val MAX_AVATAR_BASE64 = 60_000
    }
}
