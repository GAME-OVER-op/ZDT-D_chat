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
import java.util.UUID

/** Счётчики локальной активности чата: отправлено, получено, время запуска. */
data class ChatCounters(val sent: Long, val received: Long, val startedAtMs: Long)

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
    private var myProfile: MyProfile? = null

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _peers = MutableStateFlow<List<ChatPeer>>(emptyList())
    val peers: StateFlow<List<ChatPeer>> = _peers.asStateFlow()

    private val _conversations = MutableStateFlow<List<ChatConversation>>(emptyList())
    val conversations: StateFlow<List<ChatConversation>> = _conversations.asStateFlow()

    private val _counters = MutableStateFlow(ChatCounters(0L, 0L, System.currentTimeMillis()))
    val counters: StateFlow<ChatCounters> = _counters.asStateFlow()

    private var peerTimeoutMs: Long = AutoConfig.PEER_TIMEOUT_MS
    private var closed: Boolean = false

    init {
        load()
    }

    /** Добавить сообщение. false — id уже виден (дубли и replay не попадают в историю). */
    @Synchronized
    fun addMessage(msg: ChatMessage): Boolean {
        if (PrivateOutbox.pending(msg) && messageList.count(PrivateOutbox::pending) >= PrivateOutbox.LIMIT) return false
        if (!rememberId(msg.id)) return false
        val oldAttachment = msg.attachment?.id?.let(attachmentMap::get)
        messageList.add(msg)
        rememberAttachment(attachmentMap, msg.attachment)
        messageList.sortBy { it.timestampMs }
        trimHistory()
        if (!save() && (PrivateOutbox.pending(msg) || msg.attachment != null)) {
            messageList.remove(msg)
            seenIds.remove(msg.id)
            msg.attachment?.id?.let { id ->
                if (oldAttachment == null) attachmentMap.remove(id) else attachmentMap[id] = oldAttachment
            }
            publishMessages()
            return false
        }
        publishMessages()
        return true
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
        val peerChanged = previous == null ||
            previous.cryptoId != peer.cryptoId ||
            previous.role != peer.role ||
            previous.transport != peer.transport
        peerMap[peer.publicKeyHex] = keepNewerProfile(peer, previous)
        if (accepted) {
            messageList.add(message)
            rememberAttachment(attachmentMap, message.attachment)
            messageList.sortBy { it.timestampMs }
            trimHistory()
        }
        if (accepted) {
            _counters.value = _counters.value.copy(received = _counters.value.received + 1L)
        }
        // A receiver must not ACK a private message it could not persist. Leave it eligible
        // for the sender's next retry (including the same signed message ID).
        if ((accepted || peerChanged) && !save() && accepted) {
            messageList.remove(message)
            seenIds.remove(message.id)
            message.attachment?.id?.let { id ->
                if (oldAttachment == null) attachmentMap.remove(id) else attachmentMap[id] = oldAttachment
            }
            _counters.value = _counters.value.copy(received = _counters.value.received - 1L)
            publishPeers()
            publishMessages()
            return false
        }
        publishPeers()
        if (accepted) publishMessages()
        return accepted
    }

    /** Добавить или заменить пира. Смена только lastSeen на диск не пишется. */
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
        effective = keepNewerProfile(effective, previous)
        val meaningfulChange = previous == null ||
            previous.cryptoId != effective.cryptoId ||
            previous.role != effective.role ||
            previous.transport != effective.transport ||
            previous.isSelf != effective.isSelf ||
            previous.displayName != effective.displayName ||
            previous.statusText != effective.statusText ||
            previous.avatarBase64 != effective.avatarBase64 ||
            previous.profileVersion != effective.profileVersion
        peerMap[effective.publicKeyHex] = effective
        publishPeers()
        if (meaningfulChange) save()
    }

    private fun keepNewerProfile(incoming: ChatPeer, previous: ChatPeer?): ChatPeer =
        if (previous != null && previous.profileVersion > incoming.profileVersion) incoming.copy(
            displayName = previous.displayName, statusText = previous.statusText,
            avatarBase64 = previous.avatarBase64, profileVersion = previous.profileVersion,
        ) else incoming

    /** Установить таймаут онлайн-пиров. Сама проверка делается в [onlinePeers]. */
    @Synchronized
    fun markStalePeers(nowMs: Long, timeoutMs: Long = AutoConfig.PEER_TIMEOUT_MS) {
        peerTimeoutMs = timeoutMs
    }

    /** Онлайн = не старше таймаута. Локальный пир всегда считается онлайн. */
    @Synchronized
    fun onlinePeers(nowMs: Long): List<ChatPeer> =
        peerMap.values.filter { it.isSelf || nowMs - it.lastSeenAtMs <= peerTimeoutMs }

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
        publishMessages()
        computeConversations().let { _conversations.value = it }
        save()
    }

    /** Обновить статус доставки уже сохранённого исходящего сообщения. */
    @Synchronized
    fun updateDelivery(id: String, delivery: String) {
        val index = messageList.indexOfFirst { it.id == id }
        if (index < 0 || !messageList[index].outgoing || messageList[index].delivery == delivery) return
        if (messageList[index].attachment != null) return // text ACK is not a completed FILE receipt
        if (messageList[index].delivery == "DELIVERED") return
        messageList[index] = messageList[index].copy(delivery = delivery)
        publishMessages()
        save()
    }

    /**
     * Добавить или снять реакцию. Возвращает true, если список реакций изменился.
     * Повторная постановка той же реакции не создаёт дубликат.
     */
    @Synchronized
    fun addReaction(messageId: String, reaction: ChatReaction, remove: Boolean): Boolean {
        val index = messageList.indexOfFirst { it.id == messageId }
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
        publishMessages()
        save()
        return true
    }

    /** Live progress is transient; persisted delivery transitions survive a restart. */
    @Synchronized
    internal fun updateAttachmentSend(id: String, parts: Int, delivery: String? = null, confirmedBy: String? = null) {
        val index = messageList.indexOfFirst { it.id == id && it.outgoing }
        if (index == -1) return
        val message = messageList[index]
        val attachment = message.attachment ?: return
        if (message.delivery == "DELIVERED") return
        if (delivery == "DELIVERED" && (confirmedBy == null || confirmedBy != message.conversationId)) return
        val progress = if (delivery == "DELIVERED") attachment.chunksTotal else parts.coerceIn(0, attachment.chunksTotal)
        val updated = attachment.copy(chunksReceived = maxOf(attachment.chunksReceived, progress))
        val next = message.copy(attachment = updated, delivery = delivery ?: message.delivery)
        if (next == message) return
        attachmentMap[attachment.id] = updated
        messageList[index] = next
        if (next.delivery != message.delivery) save()
        publishMessages()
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
                )
            )
        }
        if (persist && !save()) {
            if (current == null) attachmentMap.remove(transferId) else attachmentMap[transferId] = current
            if (message != null) messageList[index] = message
            return false
        }
        if (message != null) publishMessages()
        return true
    }

    /** Снимок всех известных вложений: и прогресс из A, и вложения из сообщений. */
    @Synchronized
    fun attachments(): Map<String, ChatAttachment> = attachmentMap.toMap()

    /** Сообщение по id или null, если его нет в истории. */
    @Synchronized
    fun findMessage(id: String): ChatMessage? = messageList.firstOrNull { it.id == id }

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
        publishMessages()
        return true
    }

    @Synchronized
    fun removeLocalMessage(id: String): Boolean {
        val index = messageList.indexOfFirst { it.id == id }
        if (index < 0) return false
        val old = messageList.removeAt(index)
        if (!save()) { messageList.add(index, old); return false }
        publishMessages()
        return true
    }

    @Synchronized
    fun clearConversation(chat: String): Boolean {
        val before = messageList.toList()
        messageList.removeAll { it.conversationId == chat }
        if (!save()) { messageList.clear(); messageList.addAll(before); return false }
        publishMessages()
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
        conversationMeta[peerKeyHex] = ConversationMeta(
            displayName = displayName.ifEmpty { previous?.displayName ?: "" },
            cryptoId = cryptoId.ifEmpty { previous?.cryptoId ?: "" },
            readTs = previous?.readTs ?: 0L
        )
        publishConversations()
        save()
    }

    /** Отметить беседу прочитанной: непрочитанными останутся только новые входящие. */
    @Synchronized
    fun markConversationRead(id: String) {
        if (id.isBlank()) return
        val previous = conversationMeta[id]
        conversationMeta[id] = ConversationMeta(
            displayName = previous?.displayName ?: "",
            cryptoId = previous?.cryptoId ?: "",
            readTs = System.currentTimeMillis()
        )
        publishConversations()
        save()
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
        for (message in messageList) {
            if (message.conversationId.isNotEmpty() && message.conversationId != selfKey) {
                ids.add(message.conversationId)
            }
        }

        val lastByConversation = HashMap<String, ChatMessage>()
        val unreadByConversation = HashMap<String, Int>()
        for (message in messageList) {
            val id = message.conversationId.ifEmpty { GENERAL_ID }
            val previous = lastByConversation[id]
            if (previous == null || message.timestampMs >= previous.timestampMs) {
                lastByConversation[id] = message
            }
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

    private fun publishConversations() {
        _conversations.value = computeConversations()
    }

    /**
     * Подписанные wire-кадры для синхронизации истории: только непустые [ChatMessage.wire],
     * у которых timestampMs >= [sinceMs], старые сначала, не больше [limit] штук.
     */
    @Synchronized
    fun framesForHistory(sinceMs: Long, limit: Int, recipient: String = "", includeGeneral: Boolean = true): List<String> {
        if (limit <= 0) return emptyList()
        return messageList.asSequence()
            .filter { (it.timestampMs >= sinceMs || it.revisionAt >= sinceMs) && (it.wire.isNotEmpty() || it.revisionWire.isNotEmpty()) }
            .filterNot { PrivateOutbox.pending(it) || it.delivery == "KEY_CHANGED" || it.delivery == "EXPIRED" }
            .filter { (includeGeneral && it.conversationId == GENERAL_ID) || (recipient.isNotEmpty() && it.outgoing && it.conversationId == recipient) }
            .sortedBy { it.timestampMs }
            .flatMap { sequenceOf(it.wire, it.revisionWire).filter(String::isNotEmpty) }
            .take(limit)
            .toList()
    }

    @Synchronized
    fun incrementSent(): Long {
        val next = _counters.value.copy(sent = _counters.value.sent + 1L)
        _counters.value = next
        save()
        return next.sent
    }

    @Synchronized
    fun incrementReceived(): Long {
        val next = _counters.value.copy(received = _counters.value.received + 1L)
        _counters.value = next
        save()
        return next.received
    }

    /** Очистить историю сообщений; пиры, счётчики и виденные id не трогаются. */
    @Synchronized
    fun clearMessages() {
        if (messageList.isEmpty()) return
        messageList.clear()
        publishMessages()
        save()
    }

    /** Финальное сохранение. Дальнейшие изменения остаются только в памяти. */
    @Synchronized
    fun close() {
        if (closed) return
        save()
        closed = true
    }

    private fun rememberId(id: String): Boolean {
        if (id.isBlank()) return false
        if (seenIds.containsKey(id)) return false
        seenIds[id] = System.currentTimeMillis()
        trimSeenIds()
        return true
    }

    private fun trimSeenIds() {
        val now = System.currentTimeMillis()
        seenIds.entries.removeIf { now - it.value > AutoConfig.MAX_PAST_SKEW_MS }
        while (seenIds.size > MAX_SEEN_IDS) {
            seenIds.remove(seenIds.keys.first())
        }
    }

    private fun trimHistory() {
        while (messageList.size > AutoConfig.MESSAGE_HISTORY_LIMIT) {
            val removable = messageList.indexOfFirst { !PrivateOutbox.pending(it) }
            if (removable < 0) break
            messageList.removeAt(removable)
        }
    }

    private fun publishMessages() {
        _messages.value = messageList.toList()
        publishConversations()
    }

    private fun publishPeers() {
        _peers.value = peerMap.values.toList()
        publishConversations()
    }

    private fun load() {
        if (!storageFile.isFile) return
        val raw = try {
            storageFile.readText(Charsets.UTF_8)
        } catch (_: Throwable) {
            // Файл есть, но прочитать его нельзя: сохраняем Original под другим именем,
            // чтобы следующая запись не уничтожила историю без следа.
            runCatching {
                storageFile.renameTo(File(storageFile.path + ".unreadable-" + System.currentTimeMillis()))
            }
            return
        }
        val loadedMessages = mutableListOf<ChatMessage>()
        val loadedPeers = LinkedHashMap<String, ChatPeer>()
        val loadedSeen = LinkedHashMap<String, Long>()
        val loadedAttachments = LinkedHashMap<String, ChatAttachment>()
        val loadedConversations = LinkedHashMap<String, ConversationMeta>()
        var loadedCounters: ChatCounters? = null
        var loadedProfile: MyProfile? = null
        for (line in raw.lineSequence()) {
            parseMessage(line)?.let { loadedMessages += it; continue }
            parsePeer(line)?.let { loadedPeers[it.publicKeyHex] = it; continue }
            parseAttachment(line)?.let { loadedAttachments[it.id] = it; continue }
            parseProfile(line)?.let { loadedProfile = it; continue }
            parseConversation(line)?.let { loadedConversations[it.first] = it.second; continue }
            parseCounters(line)?.let { loadedCounters = it; continue }
            parseSeen(line)?.let { loadedSeen[it.first] = it.second }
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
        loadedCounters?.let { _counters.value = it }
        publishMessages()
        publishPeers()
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
                    "WAIT_ACK" -> message.copy(delivery = "SENT")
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
            )
        )
    )

    private fun decodeAttachment(value: String): ChatAttachment? {
        if (value.isEmpty()) return null
        return try {
            val decoded = unb64(value)
            val f = FieldCodec.decode(decoded, 9) ?: FieldCodec.decode(decoded, 8) ?: return null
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

    @Synchronized
    private fun save(): Boolean {
        if (closed) return false
        try {
            storageFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val tmp = File(storageFile.path + ".tmp-" + UUID.randomUUID())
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
                val c = _counters.value
                writer.write("C|${c.sent}|${c.received}|${c.startedAtMs}")
                writer.newLine()
                for ((id, ts) in seenIds) {
                    writer.write("S|${b64(id)}|$ts")
                    writer.newLine()
                }
            }
            if (!tmp.renameTo(storageFile)) {
                tmp.copyTo(storageFile, overwrite = true)
                tmp.delete()
            }
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    private fun b64(value: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun unb64(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)

    private companion object {
        const val MAX_SEEN_IDS = 5000
        const val REACTION_SEP = '\u001F'
        const val GENERAL_ID = "general"
    }
}
