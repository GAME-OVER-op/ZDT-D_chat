package com.zdtd.chat.store

import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.ChatAttachment
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.core.ChatPeer
import com.zdtd.chat.core.ChatReaction
import com.zdtd.chat.core.ChatRole
import com.zdtd.chat.core.ChatType
import com.zdtd.chat.core.FieldCodec
import com.zdtd.chat.core.PrivateOutbox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Base64
import java.util.BitSet
import java.util.UUID

/** Счётчики локальной активности чата: отправлено, получено, время запуска. */
data class ChatCounters(val sent: Long, val received: Long, val startedAtMs: Long)

/**
 * Незавершённая передача вложения. Переживает перезапуск процесса и смену маршрута:
 * [parts] — индексы уже отправленных (isOutgoing) или уже записанных на диск частей.
 */
internal data class AttachmentTransferState(
    val id: String,
    val localPath: String,
    val sha256: String,
    val total: Int,
    val conversationId: String,
    val parts: BitSet = BitSet(),
    val outgoing: Boolean = true,
    val startedAtMs: Long = System.currentTimeMillis(),
)

internal data class ChatStoreSnapshot(
    val messages: List<ChatMessage>,
    val peers: List<ChatPeer>,
    val conversations: List<ChatConversation>,
    val counters: ChatCounters,
)

/** Профиль «я»: хранится отдельной строкой PR и не привязан к конкретному пиру. */
private data class MyProfile(
    val displayName: String,
    val statusText: String,
    val avatarBase64: String,
    val version: Long
)

/** Метаданные беседы, которые нельзя вывести из сообщений и пиров. */
private data class ConversationMeta(
    val displayName: String,
    val cryptoId: String,
    val readTs: Long
)

/**
 * Локальное хранилище чата. Чисто JVM-совместимо: ни Android API, ни JSON-парсеров.
 *
 * Файл — простой текст, одна запись на строку. Все строковые значения кодируются
 * url-safe base64 без padding, поэтому разделитель '|' и переводы строк в тексте
 * сообщений не ломают разбор. Числа и флаги пишутся как есть.
 *
 *   M|<id>|<authorKey>|<authorCryptoId>|<role>|<text>|<timestampMs>|<outgoing>|<delivery>
 *       |<attachmentB64>|<reactionsB64>|<replyToB64>|<wireB64>|<conversationIdB64>
 *   P|<publicKey>|<cryptoId>|<role>|<lastSeenMs>|<transport>|<isSelf>
 *   A|<transferIdB64>|<received>|<pathB64>|<total>   — прогресс вложений (total не обязателен)
 *   PR|<nameB64>|<statusB64>|<avatarB64>|<version>   — профиль «я»
 *   V|<peerKeyB64>|<displayNameB64>|<cryptoIdB64>|<encrypted>|<readTs> — метаданные беседы
 *   C|<sent>|<received>|<startedAtMs>
 *   S|<id>|<lastSeenMs>     — виденные id для защиты от повторной доставки
 *   T|<transferB64>|<pathB64>|<shaB64>|<total>|<chatB64>|<outgoing>|<startedAtMs>|<partsCsv>
 *                           — незавершённые передачи вложений
 *   R|<aliasB64>|<messageIdB64> — второй id сообщения с вложением (для реакций)
 *
 * Старые строки M (9–13 полей) и A (4 поля) грузятся как раньше: недостающие значения
 * считаются пустыми, conversationId — "general". Сохранение атомарное: уникальный
 * temp-файл, потом rename.
 * Битые строки при загрузке пропускаются; если прочитать файл вообще нельзя, он
 * переименовывается в `.unreadable-*` вместо молчаливой перезаписи.
 */
class ChatStore(private val storageFile: File) {

    private val messageList = mutableListOf<ChatMessage>()
    private val peerMap = LinkedHashMap<String, ChatPeer>()
    private val seenIds = LinkedHashMap<String, Long>()
    private val attachmentMap = LinkedHashMap<String, ChatAttachment>()
    /** readTs — отметка прочтения: входящие старше не считаются непрочитанными. */
    private val conversationMeta = LinkedHashMap<String, ConversationMeta>()
    /** Ключ — "o:wireId" для исходящих и "i:localId" для входящих передач. */
    private val transfers = LinkedHashMap<String, AttachmentTransferState>()
    /** Алиас вида file-<хэш> для сообщения, сохранённого под другим id. */
    private val messageAliases = LinkedHashMap<String, String>()
    private var myProfile: MyProfile? = null

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _peers = MutableStateFlow<List<ChatPeer>>(emptyList())
    val peers: StateFlow<List<ChatPeer>> = _peers.asStateFlow()

    private val _conversations = MutableStateFlow<List<ChatConversation>>(emptyList())
    val conversations: StateFlow<List<ChatConversation>> = _conversations.asStateFlow()

    private val _counters = MutableStateFlow(ChatCounters(0L, 0L, System.currentTimeMillis()))
    val counters: StateFlow<ChatCounters> = _counters.asStateFlow()

    private val _snapshots = MutableStateFlow(ChatStoreSnapshot(emptyList(), emptyList(), emptyList(), _counters.value))
    internal val snapshots: StateFlow<ChatStoreSnapshot> = _snapshots.asStateFlow()

    @Volatile private var peerTimeoutMs: Long = AutoConfig.PEER_TIMEOUT_MS
    private var closed: Boolean = false
    private var canWrite = true

    init {
        load()
    }

    /** Добавить сообщение. false — id уже виден (дубли и replay не попадают в историю). */
    @Synchronized
    fun addMessage(msg: ChatMessage): Boolean = insertMessage(msg, countSent = false)

    @Synchronized
    internal fun recordOutgoing(msg: ChatMessage): Boolean = insertMessage(msg, countSent = true)

    private fun insertMessage(msg: ChatMessage, countSent: Boolean): Boolean {
        if (PrivateOutbox.pending(msg) && messageList.count(PrivateOutbox::pending) >= PrivateOutbox.LIMIT) return false
        if (!rememberId(msg.id)) return false
        val oldAttachment = msg.attachment?.id?.let(attachmentMap::get)
        insertByTimestamp(msg)
        rememberAttachment(attachmentMap, msg.attachment)
        val evicted = trimHistory()
        val counters = _counters.value.let { if (countSent) it.copy(sent = it.sent + 1L) else it }
        if (!save(counters) && (countSent || PrivateOutbox.pending(msg) || msg.attachment != null)) {
            restoreEvicted(evicted)
            messageList.remove(msg)
            seenIds.remove(msg.id)
            msg.attachment?.id?.let { id ->
                if (oldAttachment == null) attachmentMap.remove(id) else attachmentMap[id] = oldAttachment
            }
            return false
        }
        publish(messages = true, summaries = true, counters = counters)
        return true
    }

    /** A validated history batch contains synced text only; persist it in one transaction. */
    @Synchronized
    internal fun addSyncedMessages(batch: List<ChatMessage>): List<ChatMessage> {
        val accepted = batch.filter { it.delivery == "SYNCED" && !it.outgoing && it.attachment == null &&
            rememberId(it.id, prune = false) }
        if (accepted.isEmpty()) return emptyList()
        val previousMeta = HashMap<String, ConversationMeta?>()
        for (message in accepted) {
            val id = message.conversationId
            if (id.isEmpty() || id == GENERAL_ID || id != message.authorKeyHex || message.authorCryptoId.isBlank()) continue
            if (id !in previousMeta) previousMeta[id] = conversationMeta[id]
            val old = conversationMeta[id]
            conversationMeta[id] = ConversationMeta(old?.displayName.orEmpty(), message.authorCryptoId, old?.readTs ?: 0L)
        }
        accepted.forEach(::insertByTimestamp)
        val evicted = trimHistory()
        if (!save()) {
            restoreEvicted(evicted)
            for (added in accepted) {
                val index = messageList.indexOfFirst { it === added }
                if (index >= 0) messageList.removeAt(index)
                seenIds.remove(added.id)
            }
            for ((id, previous) in previousMeta) {
                if (previous == null) conversationMeta.remove(id) else conversationMeta[id] = previous
            }
            return emptyList()
        }
        trimSeenIds()
        publish(messages = true, summaries = true)
        return accepted
    }

    /**
     * Один вызов для входящего MSG: пир, сообщение и счётчик пишутся на диск один раз,
     * а не тремя полными перезаписями истории подряд.
     */
    @Synchronized
    fun recordIncoming(message: ChatMessage, peer: ChatPeer): Boolean {
        val accepted = rememberId(message.id)
        val oldAttachment = message.attachment?.id?.let(attachmentMap::get)
        val previous = peerMap[peer.publicKeyHex]
        val effectivePeer = mergePeer(peer, previous)
        peerMap[peer.publicKeyHex] = effectivePeer
        val summaries = affectsConversations(effectivePeer, previous)
        val peerChanged = summaries || previous == null || previous.role != effectivePeer.role || previous.statusText != effectivePeer.statusText
        val evicted = if (accepted) {
            insertByTimestamp(message)
            rememberAttachment(attachmentMap, message.attachment)
            trimHistory()
        } else emptyList()
        val counters = _counters.value.let { if (accepted) it.copy(received = it.received + 1L) else it }
        // A receiver must not ACK a private message it could not persist. Leave it eligible
        // for the sender's next retry (including the same signed message ID).
        if ((accepted || peerChanged) && !save(counters) && accepted) {
            restoreEvicted(evicted)
            messageList.remove(message)
            seenIds.remove(message.id)
            message.attachment?.id?.let { id ->
                if (oldAttachment == null) attachmentMap.remove(id) else attachmentMap[id] = oldAttachment
            }
            publish(peers = effectivePeer != previous, summaries = summaries)
            return false
        }
        publish(messages = accepted, peers = effectivePeer != previous, summaries = summaries || accepted, counters = counters)
        return accepted
    }

    /** Обновить профиль пира. Текущая связность (lastSeen/маршрут) не требует записи истории. */
    @Synchronized
    fun addPeer(peer: ChatPeer) {
        var effective = peer
        if (effective.isSelf) {
            val stored = myProfile
            val emptyProfile = effective.displayName.isEmpty() && effective.statusText.isEmpty() &&
                effective.avatarBase64.isEmpty() && effective.profileVersion == 0L
            if (stored != null && emptyProfile) {
                // Локальный пир создаётся заново при каждом запуске — не теряем сохранённый профиль.
                effective = effective.copy(
                    displayName = stored.displayName,
                    statusText = stored.statusText,
                    avatarBase64 = stored.avatarBase64,
                    profileVersion = stored.version
                )
            } else {
                myProfile = MyProfile(
                    effective.displayName,
                    effective.statusText,
                    effective.avatarBase64,
                    effective.profileVersion
                )
            }
        }
        val previous = peerMap[effective.publicKeyHex]
        effective = mergePeer(effective, previous)
        val summaries = affectsConversations(effective, previous)
        val meaningfulChange = summaries || previous == null ||
            previous.role != effective.role || previous.statusText != effective.statusText
        peerMap[effective.publicKeyHex] = effective
        if (meaningfulChange) save()
        if (effective != previous) publish(peers = true, summaries = summaries)
    }

    private fun mergePeer(incoming: ChatPeer, previous: ChatPeer?): ChatPeer {
        if (previous == null) return incoming
        val latest = if (incoming.lastSeenAtMs < previous.lastSeenAtMs) incoming.copy(
            lastSeenAtMs = previous.lastSeenAtMs, transport = previous.transport,
        ) else incoming
        return if (previous.profileVersion > latest.profileVersion) latest.copy(
            displayName = previous.displayName, statusText = previous.statusText,
            avatarBase64 = previous.avatarBase64, profileVersion = previous.profileVersion,
        ) else latest
    }

    private fun affectsConversations(next: ChatPeer, previous: ChatPeer?): Boolean = previous == null ||
        previous.cryptoId != next.cryptoId || previous.isSelf != next.isSelf ||
        previous.displayName != next.displayName || previous.avatarBase64 != next.avatarBase64 ||
        previous.profileVersion != next.profileVersion

    /** Установить таймаут онлайн-пиров. Сама проверка делается в [onlinePeers]. */
    @Synchronized
    fun markStalePeers(nowMs: Long, timeoutMs: Long = AutoConfig.PEER_TIMEOUT_MS) {
        peerTimeoutMs = timeoutMs
    }

    /** Онлайн = не старше таймаута. Локальный пир всегда считается онлайн. */
    fun onlinePeers(nowMs: Long): List<ChatPeer> =
        snapshots.value.peers.filter { it.isSelf || nowMs - it.lastSeenAtMs <= peerTimeoutMs }

    /**
     * Миграция старых сообщений: в早期 версии входящий личный кадр сохранялся
     * с conversationId = собственный ключ. Возвращаем его настоящему автору.
     */
    @Synchronized
    fun updateConversationId(messageId: String, conversationId: String) {
        if (conversationId.isBlank()) return
        val index = messageList.indexOfFirst { it.id == messageId }
        if (index < 0 || messageList[index].conversationId == conversationId) return
        messageList[index] = messageList[index].copy(conversationId = conversationId)
        save()
        publish(messages = true, summaries = true)
    }

    @Synchronized
    internal fun migrateIncomingConversations(selfKey: String) {
        var changed = false
        for ((index, message) in messageList.withIndex()) {
            if (message.conversationId != selfKey || message.outgoing || message.authorKeyHex.isBlank()) continue
            messageList[index] = message.copy(conversationId = message.authorKeyHex)
            changed = true
        }
        if (!changed) return
        save()
        publish(messages = true, summaries = true)
    }

    /** Обновить статус доставки уже сохранённого исходящего сообщения. */
    @Synchronized
    fun updateDelivery(id: String, delivery: String) {
        val index = messageList.indexOfFirst { it.id == id }
        if (index < 0 || !messageList[index].outgoing || messageList[index].delivery == delivery) return
        if (messageList[index].attachment != null) return // text ACK is not a completed FILE receipt
        if (messageList[index].delivery == "DELIVERED") return
        messageList[index] = messageList[index].copy(delivery = delivery)
        save()
        publish(messages = true)
    }

    /**
     * Добавить или снять реакцию. Возвращает true, если список реакций изменился.
     * Повторная постановка той же реакции не создаёт дубликат.
     */
    @Synchronized
    fun addReaction(messageId: String, reaction: ChatReaction, remove: Boolean): Boolean {
        val index = messageList.indexOfFirst { it.id == resolveMessageId(messageId) }
        if (index < 0) return false
        val message = messageList[index]
        val hasReaction = message.reactions.any {
            it.emoji == reaction.emoji && it.authorKeyHex == reaction.authorKeyHex
        }
        if (message.deleted || remove != hasReaction) return false
        val next = if (remove) {
            message.reactions.filterNot {
                it.emoji == reaction.emoji && it.authorKeyHex == reaction.authorKeyHex
            }
        } else {
            message.reactions + reaction
        }
        messageList[index] = message.copy(reactions = next)
        save()
        publish(messages = true)
        return true
    }

    /** Live progress is transient; persisted delivery transitions survive a restart. */
    @Synchronized
    internal fun updateAttachmentSend(id: String, parts: Int, delivery: String? = null, confirmedBy: String? = null,
        confirmedDigest: String = ""): Boolean {
        val index = messageList.indexOfFirst { it.id == id && it.outgoing }
        if (index == -1) return false
        val message = messageList[index]
        val attachment = message.attachment ?: return false
        if (delivery == "DELIVERED" && (confirmedBy == null || confirmedBy != message.conversationId ||
                confirmedDigest != attachment.sha256)) return false
        if (message.delivery == "DELIVERED") return true
        val progress = if (delivery == "DELIVERED") attachment.chunksTotal else parts.coerceIn(0, attachment.chunksTotal)
        val updated = attachment.copy(chunksReceived = maxOf(attachment.chunksReceived, progress))
        val next = message.copy(attachment = updated, delivery = delivery ?: message.delivery)
        if (next == message) return true
        attachmentMap[attachment.id] = updated
        messageList[index] = next
        if (next.delivery != message.delivery && !save() && next.delivery == "DELIVERED") {
            attachmentMap[attachment.id] = attachment
            messageList[index] = message
            return false
        }
        publish(messages = true)
        return true
    }

    /** Записать или обновить прогресс получения вложения по его transferId. */
    @Synchronized
    fun recordAttachment(transferId: String, chunksReceived: Int, total: Int, localPath: String, warning: String = "", persist: Boolean = true): Boolean {
        if (transferId.isBlank()) return false
        val current = attachmentMap[transferId]
        val updated = ChatAttachment(
            id = transferId,
            name = current?.name ?: "",
            mime = current?.mime ?: "",
            sizeBytes = current?.sizeBytes ?: 0L,
            chunksTotal = if (total > 0) total else current?.chunksTotal ?: 0,
            chunksReceived = chunksReceived.coerceAtLeast(0),
            localPath = localPath.ifEmpty { current?.localPath ?: "" },
            kind = current?.kind ?: AttachmentKind.FILE,
            warning = warning.ifEmpty { current?.warning.orEmpty() },
            sha256 = current?.sha256.orEmpty(),
        )
        attachmentMap[transferId] = updated
        // ВАЖНО: обновляем и само сообщение — иначе картинка останется с пустым localPath
        // и интерфейс не сможет её показать после сборки чанков.
        val index = messageList.indexOfFirst { it.attachment?.id == transferId }
        val message = messageList.getOrNull(index)
        if (message != null) {
            val base = message.attachment ?: updated
            messageList[index] = message.copy(
                attachment = updated.copy(
                    name = updated.name.ifEmpty { base.name },
                    mime = updated.mime.ifEmpty { base.mime },
                    sizeBytes = if (updated.sizeBytes > 0L) updated.sizeBytes else base.sizeBytes,
                    chunksTotal = if (updated.chunksTotal > 0) updated.chunksTotal else base.chunksTotal,
                    localPath = if (updated.warning.isNotEmpty()) "" else updated.localPath.ifEmpty { base.localPath },
                    kind = if (updated.name.isEmpty()) base.kind else updated.kind,
                    warning = updated.warning.ifEmpty { base.warning },
                    sha256 = updated.sha256.ifEmpty { base.sha256 },
                )
            )
        }
        if (persist && !save()) {
            if (current == null) attachmentMap.remove(transferId) else attachmentMap[transferId] = current
            if (message != null) messageList[index] = message
            return false
        }
        if (message != null) publish(messages = true)
        return true
    }

    /** Снимок всех известных вложений: и прогресс из A, и вложения из сообщений. */
    @Synchronized
    fun attachments(): Map<String, ChatAttachment> = attachmentMap.toMap()

    /** Сообщение по id или его алиасу; null, если его нет в истории. */
    @Synchronized
    fun findMessage(id: String): ChatMessage? {
        val resolved = resolveMessageId(id)
        return snapshots.value.messages.firstOrNull { it.id == resolved }
    }

    /**
     * Запомнить второй id сообщения с вложением. Отправитель знает его как file-<nonce>,
     * получатель — как file-<хэш>; обе стороны должны находить реакции по любому из id.
     */
    @Synchronized
    internal fun putMessageAlias(alias: String, messageId: String): Boolean {
        if (alias.isBlank() || messageId.isBlank() || alias == messageId) return false
        if (messageAliases[alias] == messageId) return false
        if (messageAliases.size >= MAX_MESSAGE_ALIASES) messageAliases.remove(messageAliases.keys.first())
        messageAliases[alias] = messageId
        return save()
    }

    private fun resolveMessageId(id: String): String = messageAliases[id] ?: id

    private fun transferKey(id: String, outgoing: Boolean): String = if (outgoing) "o:$id" else "i:$id"

    /** Начать или заменить состояние передачи. Возвращает false, если записать не удалось. */
    @Synchronized
    internal fun recordAttachmentTransfer(state: AttachmentTransferState): Boolean {
        if (state.id.isBlank() || state.total <= 0) return false
        transfers[transferKey(state.id, state.outgoing)] = state.copy(parts = state.parts.clone() as BitSet)
        return save()
    }

    @Synchronized
    internal fun attachmentTransfer(id: String, outgoing: Boolean): AttachmentTransferState? =
        transfers[transferKey(id, outgoing)]?.let { it.copy(parts = it.parts.clone() as BitSet) }

    @Synchronized
    internal fun outgoingAttachmentTransfers(): List<AttachmentTransferState> = transfers.values
        .filter { it.outgoing }
        .map { it.copy(parts = it.parts.clone() as BitSet) }

    @Synchronized
    internal fun incomingAttachmentTransfers(): List<AttachmentTransferState> = transfers.values
        .filterNot { it.outgoing }
        .map { it.copy(parts = it.parts.clone() as BitSet) }

    /** Отметить часть как отправленную/полученную; [persist] решает, писать ли диск сразу. */
    @Synchronized
    internal fun markAttachmentTransferPart(id: String, outgoing: Boolean, index: Int, persist: Boolean): Boolean {
        val state = transfers[transferKey(id, outgoing)] ?: return false
        if (index < 0 || index >= state.total || state.parts[index]) return false
        state.parts.set(index)
        return !persist || save()
    }

    @Synchronized
    internal fun forgetAttachmentTransfer(id: String, outgoing: Boolean): Boolean {
        if (transfers.remove(transferKey(id, outgoing)) == null) return false
        return save()
    }

    @Synchronized
    fun changeMessage(id: String, author: String, chat: String, revision: Long, wire: String, text: String?): Boolean {
        val index = messageList.indexOfFirst { it.id == id && it.authorKeyHex == author && it.conversationId == chat }
        if (index < 0) return false
        val old = messageList[index]
        if (old.deleted || old.delivery == "SYSTEM" || revision < old.timestampMs || revision < old.revisionAt ||
            (revision == old.revisionAt && wire <= old.revisionWire) || (text != null && old.attachment != null)) return false
        messageList[index] = if (text == null) old.copy(text = "", attachment = null, reactions = emptyList(), wire = "",
            revisionAt = revision, revisionWire = wire, deleted = true) else old.copy(text = text, revisionAt = revision, revisionWire = wire)
        if (!save()) { messageList[index] = old; return false }
        publish(messages = true, summaries = true)
        return true
    }

    @Synchronized
    fun removeLocalMessage(id: String): Boolean {
        val index = messageList.indexOfFirst { it.id == id }
        if (index < 0) return false
        val old = messageList.removeAt(index)
        if (!save()) { messageList.add(index, old); return false }
        publish(messages = true, summaries = true)
        return true
    }

    @Synchronized
    fun clearConversation(chat: String): Boolean {
        val before = messageList.toList()
        if (!messageList.removeAll { it.conversationId == chat }) return true
        if (!save()) { messageList.clear(); messageList.addAll(before); return false }
        publish(messages = true, summaries = true)
        return true
    }

    /** Создать или обновить личную беседу. Идентификатор — hex публичного ключа собеседника. */
    @Synchronized
    fun ensureConversation(
        peerKeyHex: String,
        displayName: String = "",
        cryptoId: String = ""
    ) {
        if (peerKeyHex.isBlank()) return
        val previous = conversationMeta[peerKeyHex]
        val next = ConversationMeta(
            displayName = displayName.ifEmpty { previous?.displayName ?: "" },
            cryptoId = cryptoId.ifEmpty { previous?.cryptoId ?: "" },
            readTs = previous?.readTs ?: 0L
        )
        if (previous == next) return
        conversationMeta[peerKeyHex] = next
        save()
        publish(summaries = true)
    }

    /** Отметить беседу прочитанной: непрочитанными останутся только новые входящие. */
    @Synchronized
    fun markConversationRead(id: String, displayName: String = "", cryptoId: String = "") {
        if (id.isBlank()) return
        val previous = conversationMeta[id]
        val next = ConversationMeta(
            displayName = displayName.ifEmpty { previous?.displayName.orEmpty() },
            cryptoId = cryptoId.ifEmpty { previous?.cryptoId.orEmpty() },
            readTs = maxOf(previous?.readTs ?: 0L, System.currentTimeMillis()),
        )
        if (next == previous) return
        conversationMeta[id] = next
        save()
        publish(summaries = true)
    }

    /** Общий чат первый, затем личные беседы; сводка считается из сообщений и пиров. */
    private fun computeConversations(): List<ChatConversation> {
        val ids = LinkedHashSet<String>()
        val selfKey = peerMap.values.firstOrNull { it.isSelf }?.publicKeyHex.orEmpty()
        ids.add(GENERAL_ID)
        for (id in conversationMeta.keys) {
            // Старые версии могли сохранить «диалог с собой» — такие беседы не показываем.
            if (id.isNotBlank() && id != selfKey) ids.add(id)
        }
        val lastByConversation = HashMap<String, ChatMessage>()
        val unreadByConversation = HashMap<String, Int>()
        for (message in messageList) {
            val id = message.conversationId.ifEmpty { GENERAL_ID }
            if (id == selfKey) continue
            ids.add(id)
            // messageList is already in timestamp order (including equal-timestamp insertion order).
            lastByConversation[id] = message
            if (!message.outgoing && message.delivery == "RECEIVED") {
                val readTs = conversationMeta[id]?.readTs ?: 0L
                if (message.timestampMs > readTs) {
                    unreadByConversation[id] = (unreadByConversation[id] ?: 0) + 1
                }
            }
        }

        return ids.map { id ->
            val meta = conversationMeta[id]
            val peer = if (id == GENERAL_ID) null else peerMap[id]
            val last = lastByConversation[id]
            ChatConversation(
                id = id,
                type = if (id == GENERAL_ID) ChatType.GENERAL else ChatType.PRIVATE,
                peerKeyHex = if (id == GENERAL_ID) "" else id,
                displayName = peer?.displayName?.takeIf { peer.profileVersion > 0 && it.isNotBlank() }
                    ?: meta?.displayName?.ifEmpty { peer?.displayName ?: "" } ?: peer?.displayName.orEmpty(),
                cryptoId = meta?.cryptoId?.ifEmpty { peer?.cryptoId ?: "" }
                    ?: peer?.cryptoId ?: "",
                lastText = last?.let { message ->
                    if (message.deleted) "Сообщение удалено" else message.text.ifBlank { message.attachment?.name.orEmpty() }
                }.orEmpty(),
                lastTs = last?.timestampMs ?: 0L,
                unread = unreadByConversation[id] ?: 0,
                avatarBase64 = peer?.avatarBase64.orEmpty()
            )
        }
    }

    /**
     * Подписанные wire-кадры для синхронизации истории: только непустые [ChatMessage.wire],
     * у которых timestampMs >= [sinceMs], старые сначала, не больше [limit] штук.
     */
    fun framesForHistory(sinceMs: Long, limit: Int, recipient: String = "", includeGeneral: Boolean = true): List<String> {
        if (limit <= 0) return emptyList()
        return snapshots.value.messages.asSequence()
            .filter { (it.timestampMs >= sinceMs || it.revisionAt >= sinceMs) && (it.wire.isNotEmpty() || it.revisionWire.isNotEmpty()) }
            .filterNot { PrivateOutbox.pending(it) || it.delivery == "KEY_CHANGED" || it.delivery == "EXPIRED" }
            .filter { (includeGeneral && it.conversationId == GENERAL_ID) || (recipient.isNotEmpty() && it.outgoing && it.conversationId == recipient) }
            .flatMap { sequenceOf(it.wire, it.revisionWire).filter(String::isNotEmpty) }
            .take(limit)
            .toList()
    }

    @Synchronized
    fun incrementSent(): Long {
        val next = _counters.value.copy(sent = _counters.value.sent + 1L)
        save(next)
        publish(counters = next)
        return next.sent
    }

    @Synchronized
    fun incrementReceived(): Long {
        val next = _counters.value.copy(received = _counters.value.received + 1L)
        save(next)
        publish(counters = next)
        return next.received
    }

    /** Очистить историю сообщений; пиры, счётчики и виденные id не трогаются. */
    @Synchronized
    fun clearMessages() {
        if (messageList.isEmpty()) return
        messageList.clear()
        save()
        publish(messages = true, summaries = true)
    }

    /** Финальное сохранение. Дальнейшие изменения остаются только в памяти. */
    @Synchronized
    fun close() {
        if (closed) return
        save()
        closed = true
    }

    private fun rememberId(id: String, prune: Boolean = true): Boolean {
        if (id.isBlank()) return false
        if (seenIds.containsKey(id)) return false
        seenIds[id] = System.currentTimeMillis()
        if (prune) trimSeenIds()
        return true
    }

    private fun trimSeenIds() {
        val now = System.currentTimeMillis()
        seenIds.entries.removeIf { now - it.value > AutoConfig.MAX_PAST_SKEW_MS }
        while (seenIds.size > MAX_SEEN_IDS) {
            seenIds.remove(seenIds.keys.first())
        }
    }

    private fun insertByTimestamp(message: ChatMessage) {
        if (messageList.lastOrNull()?.timestampMs?.let { it > message.timestampMs } != true) {
            messageList.add(message)
            return
        }
        var lo = 0
        var hi = messageList.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (messageList[mid].timestampMs <= message.timestampMs) lo = mid + 1 else hi = mid
        }
        messageList.add(lo, message)
    }

    private fun trimHistory(): List<Pair<Int, ChatMessage>> {
        if (messageList.size <= AutoConfig.MESSAGE_HISTORY_LIMIT) return emptyList()
        val evicted = ArrayList<Pair<Int, ChatMessage>>()
        while (messageList.size > AutoConfig.MESSAGE_HISTORY_LIMIT) {
            val removable = messageList.indexOfFirst { !PrivateOutbox.pending(it) }
            if (removable < 0) break
            evicted += removable to messageList.removeAt(removable)
        }
        return evicted
    }

    private fun restoreEvicted(evicted: List<Pair<Int, ChatMessage>>) {
        for ((index, message) in evicted.asReversed()) messageList.add(index, message)
    }

    private fun publish(messages: Boolean = false, peers: Boolean = false, summaries: Boolean = false,
                        counters: ChatCounters = _counters.value) {
        if (messages) _messages.value = messageList.toList()
        if (peers) _peers.value = peerMap.values.toList()
        if (summaries) _conversations.value = computeConversations()
        _counters.value = counters
        _snapshots.value = ChatStoreSnapshot(_messages.value, _peers.value, _conversations.value, counters)
    }

    private fun load() {
        if (!storageFile.isFile) return
        val loadedMessages = mutableListOf<ChatMessage>()
        val loadedPeers = LinkedHashMap<String, ChatPeer>()
        val loadedSeen = LinkedHashMap<String, Long>()
        val loadedAttachments = LinkedHashMap<String, ChatAttachment>()
        val loadedConversations = LinkedHashMap<String, ConversationMeta>()
        val loadedTransfers = LinkedHashMap<String, AttachmentTransferState>()
        val loadedAliases = LinkedHashMap<String, String>()
        var loadedCounters: ChatCounters? = null
        var loadedProfile: MyProfile? = null
        try {
            storageFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) when {
                    line.startsWith("M|") -> parseMessage(line)?.let { loadedMessages += it }
                    line.startsWith("P|") -> parsePeer(line)?.let { loadedPeers[it.publicKeyHex] = it }
                    line.startsWith("A|") -> parseAttachment(line)?.let { loadedAttachments[it.id] = it }
                    line.startsWith("PR|") -> parseProfile(line)?.let { loadedProfile = it }
                    line.startsWith("V|") -> parseConversation(line)?.let { loadedConversations[it.first] = it.second }
                    line.startsWith("C|") -> parseCounters(line)?.let { loadedCounters = it }
                    line.startsWith("S|") -> parseSeen(line)?.let { loadedSeen[it.first] = it.second }
                    line.startsWith("T|") -> parseTransfer(line)?.let { loadedTransfers[transferKey(it.id, it.outgoing)] = it }
                    line.startsWith("R|") -> parseAlias(line)?.let { loadedAliases[it.first] = it.second }
                }
            }
        } catch (_: Exception) {
            // Keep an unreadable file instead of silently replacing it on the next write.
            canWrite = runCatching { storageFile.renameTo(File(storageFile.path + ".unreadable-" + System.currentTimeMillis())) }
                .getOrDefault(false)
            return
        }
        for (message in loadedMessages) rememberAttachment(loadedAttachments, message.attachment)
        myProfile = loadedProfile
        loadedProfile?.let { profile ->
            for ((key, peer) in loadedPeers) {
                if (peer.isSelf) {
                    loadedPeers[key] = peer.copy(
                        displayName = profile.displayName,
                        statusText = profile.statusText,
                        avatarBase64 = profile.avatarBase64,
                        profileVersion = profile.version
                    )
                }
            }
        }
        messageList.clear()
        messageList.addAll(loadedMessages)
        messageList.sortBy { it.timestampMs }
        trimHistory()
        peerMap.clear()
        peerMap.putAll(loadedPeers)
        seenIds.clear()
        seenIds.putAll(loadedSeen)
        trimSeenIds()
        attachmentMap.clear()
        attachmentMap.putAll(loadedAttachments)
        conversationMeta.clear()
        conversationMeta.putAll(loadedConversations)
        transfers.clear()
        transfers.putAll(loadedTransfers)
        messageAliases.clear()
        messageAliases.putAll(loadedAliases)
        publish(messages = true, peers = true, summaries = true, counters = loadedCounters ?: _counters.value)
    }

    private fun parseMessage(line: String): ChatMessage? {
        val p = line.split('|', limit = 17)
        if (p.size !in 9..17 || p[0] != "M") return null
        return try {
            ChatMessage(
                id = unb64(p[1]),
                authorKeyHex = unb64(p[2]),
                authorCryptoId = unb64(p[3]),
                authorRole = ChatRole.valueOf(p[4]),
                text = unb64(p[5]),
                timestampMs = p[6].toLong(),
                outgoing = p[7] == "1",
                delivery = unb64(p[8]),
                attachment = if (p.size >= 12) decodeAttachment(p[9]) else null,
                reactions = if (p.size >= 12) decodeReactions(p[10]) else emptyList(),
                replyToId = if (p.size >= 12) unb64(p[11]) else "",
                wire = if (p.size >= 13) unb64(p[12]) else "",
                conversationId = if (p.size >= 14) unb64(p[13]).ifEmpty { GENERAL_ID } else GENERAL_ID,
                revisionAt = p.getOrNull(14)?.toLongOrNull() ?: 0L,
                revisionWire = p.getOrNull(15)?.let(::unb64).orEmpty(),
                deleted = p.getOrNull(16) == "1",
            ).let { message ->
                if (!message.outgoing || message.attachment == null) message
                else when (message.delivery) {
                    "SENDING" -> message.copy(delivery = "FAILED")
                    "WAIT_ACK" -> message.copy(delivery = if (message.attachment.sha256.isEmpty()) "SENT" else "FAILED")
                    else -> message
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parsePeer(line: String): ChatPeer? {
        val p = line.split('|', limit = 11)
        if (p.size !in setOf(7, 11) || p[0] != "P") return null
        return try {
            ChatPeer(
                publicKeyHex = unb64(p[1]),
                cryptoId = unb64(p[2]),
                role = ChatRole.valueOf(p[3]),
                lastSeenAtMs = p[4].toLong(),
                transport = unb64(p[5]),
                isSelf = p[6] == "1",
                displayName = p.getOrNull(7)?.let(::unb64).orEmpty(),
                statusText = p.getOrNull(8)?.let(::unb64).orEmpty(),
                avatarBase64 = p.getOrNull(9)?.let(::unb64).orEmpty(),
                profileVersion = p.getOrNull(10)?.toLongOrNull() ?: 0L,
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseAttachment(line: String): ChatAttachment? {
        val p = line.split('|', limit = 5)
        if (p.size !in 4..5 || p[0] != "A") return null
        return try {
            ChatAttachment(
                id = unb64(p[1]),
                name = "",
                mime = "",
                sizeBytes = 0L,
                chunksTotal = if (p.size == 5) p[4].toInt().coerceAtLeast(0) else 0,
                chunksReceived = p[2].toInt().coerceAtLeast(0),
                localPath = unb64(p[3])
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseProfile(line: String): MyProfile? {
        val p = line.split('|', limit = 5)
        if (p.size != 5 || p[0] != "PR") return null
        return try {
            MyProfile(unb64(p[1]), unb64(p[2]), unb64(p[3]), p[4].toLong())
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseConversation(line: String): Pair<String, ConversationMeta>? {
        val p = line.split('|', limit = 6)
        if (p.size != 6 || p[0] != "V") return null
        return try {
            unb64(p[1]) to ConversationMeta(
                displayName = unb64(p[2]),
                cryptoId = unb64(p[3]),
                readTs = p[5].toLong()
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseCounters(line: String): ChatCounters? {
        val p = line.split('|', limit = 4)
        if (p.size != 4 || p[0] != "C") return null
        return try {
            ChatCounters(p[1].toLong(), p[2].toLong(), p[3].toLong())
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseSeen(line: String): Pair<String, Long>? {
        val p = line.split('|', limit = 3)
        if (p.size != 3 || p[0] != "S") return null
        return try {
            unb64(p[1]) to p[2].toLong()
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseTransfer(line: String): AttachmentTransferState? {
        val p = line.split('|', limit = 9)
        if (p.size != 9 || p[0] != "T") return null
        return try {
            val total = p[4].toInt()
            if (total <= 0) return null
            AttachmentTransferState(
                id = unb64(p[1]), localPath = unb64(p[2]), sha256 = unb64(p[3]), total = total,
                conversationId = unb64(p[5]), outgoing = p[6] == "1", startedAtMs = p[7].toLong(),
                parts = decodeParts(p[8], total),
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseAlias(line: String): Pair<String, String>? {
        val p = line.split('|', limit = 3)
        if (p.size != 3 || p[0] != "R") return null
        return try {
            unb64(p[1]) to unb64(p[2])
        } catch (_: Throwable) {
            null
        }
    }

    private fun encodeParts(parts: BitSet): String = buildString {
        var index = parts.nextSetBit(0)
        while (index >= 0) {
            if (isNotEmpty()) append(',')
            append(index)
            index = parts.nextSetBit(index + 1)
        }
    }

    private fun decodeParts(value: String, total: Int): BitSet {
        val parts = BitSet(total)
        if (value.isEmpty()) return parts
        for (item in value.split(',')) {
            val index = item.toIntOrNull() ?: return BitSet(total)
            if (index !in 0 until total) return BitSet(total)
            parts.set(index)
        }
        return parts
    }

    private fun rememberAttachment(
        target: MutableMap<String, ChatAttachment>,
        attachment: ChatAttachment?
    ) {
        if (attachment == null || attachment.id.isBlank()) return
        val previous = target[attachment.id]
        target[attachment.id] = if (previous == null) attachment else mergeAttachments(previous, attachment)
    }

    private fun mergeAttachments(a: ChatAttachment, b: ChatAttachment): ChatAttachment = ChatAttachment(
        id = a.id,
        name = a.name.ifEmpty { b.name },
        mime = a.mime.ifEmpty { b.mime },
        sizeBytes = if (a.sizeBytes != 0L) a.sizeBytes else b.sizeBytes,
        chunksTotal = if (a.chunksTotal > 0) a.chunksTotal else b.chunksTotal,
        chunksReceived = maxOf(a.chunksReceived, b.chunksReceived),
        localPath = if (a.warning.isNotEmpty() || b.warning.isNotEmpty()) "" else a.localPath.ifEmpty { b.localPath },
        kind = if (a.kind == AttachmentKind.FILE) b.kind else a.kind,
        warning = a.warning.ifEmpty { b.warning },
        sha256 = a.sha256.ifEmpty { b.sha256 },
    )

    private fun encodeAttachment(attachment: ChatAttachment): String = b64(
        FieldCodec.encode(
            listOf(
                attachment.id,
                attachment.name,
                attachment.mime,
                attachment.sizeBytes.toString(),
                attachment.chunksTotal.toString(),
                attachment.chunksReceived.toString(),
                attachment.localPath,
                attachment.kind.name,
                attachment.warning,
                attachment.sha256,
            )
        )
    )

    private fun decodeAttachment(value: String): ChatAttachment? {
        if (value.isEmpty()) return null
        return try {
            val decoded = unb64(value)
            val f = FieldCodec.decode(decoded, 10) ?: FieldCodec.decode(decoded, 9) ?: FieldCodec.decode(decoded, 8) ?: return null
            ChatAttachment(
                id = f[0],
                name = f[1],
                mime = f[2],
                sizeBytes = f[3].toLongOrNull() ?: return null,
                chunksTotal = f[4].toIntOrNull() ?: return null,
                chunksReceived = f[5].toIntOrNull() ?: 0,
                localPath = f[6],
                kind = runCatching { AttachmentKind.valueOf(f[7]) }
                    .getOrDefault(AttachmentKind.FILE),
                warning = f.getOrNull(8).orEmpty(),
                sha256 = f.getOrNull(9).orEmpty(),
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun encodeReactions(reactions: List<ChatReaction>): String = b64(
        reactions.joinToString(REACTION_SEP.toString()) {
            FieldCodec.encode(listOf(it.emoji, it.authorKeyHex))
        }
    )

    private fun decodeReactions(value: String): List<ChatReaction> {
        if (value.isEmpty()) return emptyList()
        return try {
            val raw = unb64(value)
            if (raw.isEmpty()) return emptyList()
            val result = ArrayList<ChatReaction>()
            for (part in splitOn(raw, REACTION_SEP)) {
                val f = FieldCodec.decode(part, 2) ?: continue
                result += ChatReaction(f[0], f[1])
            }
            result.distinct()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun splitOn(value: String, separator: Char): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        for (i in value.indices) {
            if (value[i] == separator) {
                parts.add(value.substring(start, i))
                start = i + 1
            }
        }
        parts.add(value.substring(start))
        return parts
    }

    private fun save(counters: ChatCounters = _counters.value): Boolean {
        if (closed || !canWrite) return false
        val tmp = File(storageFile.path + ".tmp-" + UUID.randomUUID())
        var committed = false
        try {
            storageFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (m in messageList) {
                    writer.write(
                        listOf(
                            "M", b64(m.id), b64(m.authorKeyHex), b64(m.authorCryptoId),
                            m.authorRole.name, b64(m.text), m.timestampMs.toString(),
                            if (m.outgoing) "1" else "0", b64(m.delivery),
                            m.attachment?.let(::encodeAttachment) ?: "",
                            encodeReactions(m.reactions),
                            b64(m.replyToId),
                            b64(m.wire),
                            b64(m.conversationId), m.revisionAt.toString(), b64(m.revisionWire), if (m.deleted) "1" else "0"
                        ).joinToString("|")
                    )
                    writer.newLine()
                }
                for (p in peerMap.values) {
                    writer.write(
                        listOf(
                            "P", b64(p.publicKeyHex), b64(p.cryptoId), p.role.name,
                            p.lastSeenAtMs.toString(), b64(p.transport), if (p.isSelf) "1" else "0",
                            b64(p.displayName), b64(p.statusText), b64(p.avatarBase64), p.profileVersion.toString()
                        ).joinToString("|")
                    )
                    writer.newLine()
                }
                for (a in attachmentMap.values) {
                    writer.write("A|${b64(a.id)}|${a.chunksReceived}|${b64(a.localPath)}|${a.chunksTotal}")
                    writer.newLine()
                }
                myProfile?.let { profile ->
                    writer.write(
                        listOf(
                            "PR", b64(profile.displayName), b64(profile.statusText),
                            b64(profile.avatarBase64), profile.version.toString()
                        ).joinToString("|")
                    )
                    writer.newLine()
                }
                for ((id, meta) in conversationMeta) {
                    writer.write(
                        listOf(
                            "V", b64(id), b64(meta.displayName), b64(meta.cryptoId),
                            "0", meta.readTs.toString() // Сохраняем формат, но не старый флаг шифрования.
                        ).joinToString("|")
                    )
                    writer.newLine()
                }
                writer.write("C|${counters.sent}|${counters.received}|${counters.startedAtMs}")
                writer.newLine()
                for ((id, ts) in seenIds) {
                    writer.write("S|${b64(id)}|$ts")
                    writer.newLine()
                }
                for (transfer in transfers.values) {
                    writer.write(listOf(
                        "T", b64(transfer.id), b64(transfer.localPath), b64(transfer.sha256),
                        transfer.total.toString(), b64(transfer.conversationId),
                        if (transfer.outgoing) "1" else "0", transfer.startedAtMs.toString(),
                        encodeParts(transfer.parts),
                    ).joinToString("|"))
                    writer.newLine()
                }
                for ((alias, id) in messageAliases) {
                    writer.write("R|${b64(alias)}|${b64(id)}")
                    writer.newLine()
                }
            }
            committed = tmp.renameTo(storageFile)
            return committed
        } catch (_: Exception) {
            return false
        } finally {
            if (!committed) runCatching { tmp.delete() }
        }
    }

    private fun b64(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun unb64(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)

    private companion object {
        const val MAX_SEEN_IDS = 5000
        const val MAX_MESSAGE_ALIASES = 2000
        const val REACTION_SEP = '\u001F'
        const val GENERAL_ID = "general"
    }
}
