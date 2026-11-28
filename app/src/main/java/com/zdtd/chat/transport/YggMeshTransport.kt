package com.zdtd.chat.transport

import android.os.SystemClock
import com.example.engine.YggCryptoEngine
import com.example.engine.YggNativeCoreBridge
import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.ChatFrame
import com.zdtd.chat.core.ChatProtocol
import com.zdtd.chat.core.ChatTransport
import com.zdtd.chat.core.DirectAttachmentTransport
import com.zdtd.chat.core.IncomingFrame
import com.zdtd.chat.core.TransportStatus
import com.zdtd.chat.core.CommunityRoutes
import com.zdtd.chat.core.OverlayDiscovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Транспорт поверх реального ядра Yggdrasil: один оверлейный узел на
 * AutoConfig.PROFILE_ID, вся конфигурация берётся из AutoConfig.
 */
internal class YggMeshTransport(
    private val mnemonic: List<String>,
    private val filesDir: File
) : ChatTransport, OverlayDiscovery, DirectAttachmentTransport {
    override val name = "YGG"

    private val _incoming = MutableSharedFlow<IncomingFrame>(
        extraBufferCapacity = 256
    )
    override val incoming: Flow<IncomingFrame> = _incoming

    private val _status = MutableStateFlow(TransportStatus(name, false, "не запущен"))
    override val status: Flow<TransportStatus> = _status

    private data class Route(val node: String, val at: Long)
    private val routes = LinkedHashMap<String, Route>()
    override fun localNodeKey(): String? = selfKey.takeIf { running && CommunityRoutes.nodeKey(it) }

    @Synchronized override fun learnNode(author: String, node: String, seenAt: Long) {
        if (!CommunityRoutes.nodeKey(node) || node == selfKey || (routes[author]?.at ?: 0L) > seenAt) return
        routes.remove(author)
        if (routes.size >= MAX_TRACKED_SENDERS) routes.remove(routes.keys.first())
        routes[author] = Route(node, seenAt)
    }

    override suspend fun hasAttachmentRoute(peer: String): Boolean {
        if (!running || !_status.value.available) return false
        val now = System.currentTimeMillis()
        val route = synchronized(this) { routes[peer]?.takeIf { now - it.at <= CommunityRoutes.RECONNECT_TTL } } ?: return false
        return withContext(Dispatchers.IO) {
            runCatching { YggNativeCoreBridge.hasOverlayRoute(AutoConfig.PROFILE_ID, route.node) == true }.getOrDefault(false)
        }
    }

    @Synchronized private fun targets(frame: ChatFrame): List<String> {
        val now = System.currentTimeMillis()
        routes.entries.removeIf { now - it.value.at > CommunityRoutes.RECONNECT_TTL }
        val recipient = routes[frame.toKeyHex]
        if (recipient != null) return listOf(recipient.node)
        // For a broadcast, use only known community nodes. Public bootstrap routers aren't chat members.
        if (frame.toKeyHex.isNotEmpty()) return emptyList()
        val recent = routes.values.filter { now - it.at <= CommunityRoutes.TTL }.map { it.node }
        val reconnect = if (frame.type == "HELLO") routes.values.filter { now - it.at > CommunityRoutes.TTL }.shuffled().take(4).map { it.node } else emptyList()
        return (recent + reconnect).distinct().take(64)
    }
    private val directory = YggPeerDirectory(filesDir)
    private val lifecycleLock = Any()

    @Volatile private var selfKey: String = ""
    @Volatile private var running: Boolean = false
    @Volatile private var scope: CoroutineScope = newScope()
    @Volatile private var generation: Int = 0

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun start() {
        if (!YggNativeCoreBridge.isNativeLibraryLoaded) {
            _status.value = TransportStatus(name, false, "Ядро недоступно")
            return
        }
        val myGeneration = synchronized(lifecycleLock) {
            if (running) return
            running = true
            generation
        }
        // Ядро хеширует строку как есть; Kotlin выводит ключ из слов, join с одним пробелом.
        val normalizedMnemonic = mnemonic.joinToString(" ") { it.trim() }

        val init = withContext(Dispatchers.IO) {
            synchronized(lifecycleLock) {
                if (generation != myGeneration) return@withContext null
                runCatching {
                    YggNativeCoreBridge.initCore(AutoConfig.PROFILE_ID, normalizedMnemonic, filesDir.absolutePath)
                }.getOrNull()
            }
        }
        if (myGeneration != generation || !currentCoroutineContext().isActive) {
            // stop() случился во время инициализации ядра — не воскрешаем транспорт.
            return
        }
        if (init == null || !init.ok) {
            synchronized(lifecycleLock) {
                if (generation != myGeneration) return
                running = false
                _status.value = TransportStatus(name, false, "Ядро не инициализировано")
            }
            return
        }
        // Ключ, которым ядро реально работает, важнее вычисленного: при расхождении
        // собственные кадры всё равно должны отбрасываться.
        val coreKey = YggNativeCoreBridge.extractJsonField(init.rawJson, "publicKeyHex")
            .trim().lowercase()
        selfKey = coreKey.ifBlank {
            withContext(Dispatchers.IO) {
                runCatching { YggCryptoEngine.deriveHierarchyFromMnemonic(mnemonic).yggNodePublicKeyHex.trim().lowercase() }.getOrDefault("")
            }
        }

        withContext(Dispatchers.IO) {
            for (peer in AutoConfig.BOOTSTRAP_PEERS) {
                if (myGeneration != generation || !currentCoroutineContext().isActive) return@withContext
                if (peer.isBlank()) continue
                mutatePeer(myGeneration, peer, add = true)
            }
        }
        val parentActive = currentCoroutineContext().isActive
        synchronized(lifecycleLock) {
            if (myGeneration != generation || !parentActive) return
            scope.launch { pollLoop() }
            scope.launch { statusLoop(myGeneration) }
        }
    }

    private suspend fun pollLoop() {
        while (currentCoroutineContext().isActive) {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    YggNativeCoreBridge.pollOverlay(AutoConfig.PROFILE_ID, AutoConfig.POLL_TIMEOUT_MS)
                }.getOrNull()
            }
            if (result == null || !result.ok) {
                // jni-опрос вернул ошибку сразу — не крутимся впустую.
                delay(AutoConfig.POLL_TIMEOUT_MS.toLong())
                continue
            }
            val raw = result.rawJson
            val packet = runCatching { JSONObject(raw) }.getOrNull()
            val payloadBase64 = packet?.optString("payloadBase64", "").orEmpty()
            if (payloadBase64.isBlank()) {
                // A normal timeout already blocked in JNI. Sleeping again lets a burst fill the native RX queue.
                if (packet?.optBoolean("timeout") != true) delay(AutoConfig.POLL_TIMEOUT_MS.toLong())
                continue
            }

            val sender = packet?.optString("senderPubKeyHex", "").orEmpty().trim().lowercase()
            if (sender.isBlank() || sender == selfKey) continue

            val payload = decodeBase64(payloadBase64) ?: continue
            val text = String(payload, Charsets.UTF_8)
            val frame = runCatching {
                ChatProtocol.decode(text, AutoConfig.ROOM_ID)
            }.getOrNull() ?: continue

            // Old clients have no node announcement: bind the signed HELLO to its live overlay session.
            if (frame.type == "HELLO" && frame.text.isEmpty() && kotlin.math.abs(System.currentTimeMillis() - frame.timestampMs) < CommunityRoutes.TTL &&
                ChatProtocol.verify(frame)) learnNode(frame.fromKeyHex, sender, frame.timestampMs)
            _incoming.emit(IncomingFrame(frame, name))
        }
    }

    private suspend fun statusLoop(myGeneration: Int) = coroutineScope {
        val reserve = YggPeerReserve(AutoConfig.BOOTSTRAP_PEERS)
        var preferred = directory.preferred()
        var candidates = directory.rank(directory.cached(), preferred)
        var source = if (candidates.isEmpty()) "ожидание" else "из кэша"
        var nextRefreshAt = 0L
        var candidatesExpireAt = SystemClock.elapsedRealtime() + DIRECTORY_RETENTION_MS
        var refresh: Deferred<List<YggCandidate>?>? = null
        while (currentCoroutineContext().isActive) {
            val state = readCoreState()
            val now = SystemClock.elapsedRealtime()
            if (now >= candidatesExpireAt) {
                candidates = emptyList()
                candidatesExpireAt = Long.MAX_VALUE
                source = "снимок устарел"
            }
            val pending = refresh
            if (pending?.isCompleted == true) {
                val fresh = pending.await()
                refresh = null
                if (!fresh.isNullOrEmpty()) {
                    candidates = directory.rank(fresh, preferred)
                    candidatesExpireAt = now + DIRECTORY_RETENTION_MS
                    source = "обновлён"
                } else {
                    source = if (candidates.isEmpty()) "нет доступных записей" else "офлайн, используется кэш"
                }
                reserve.retryRoundIfExhausted(candidates)
            }
            if (state?.available == true) {
                val confirmed = state.livePeers.keys.mapNotNull(YggPeerDirectory::endpointId).toSet()
                if (confirmed.isNotEmpty()) {
                    val working = candidates.filter { it.endpoint in confirmed }.map { it.key }
                    val next = (working + preferred).distinct().take(8)
                    if (next != preferred) {
                        preferred = next
                        directory.rememberSuccess(next)
                    }
                }
                // Кэшированные маршруты пробуются немедленно, HTTPS не блокирует опрос ядра.
                reserve.update(candidates, state.livePeers.keys, now,
                    add = { mutatePeer(myGeneration, it, add = true) },
                    remove = { mutatePeer(myGeneration, it, add = false) },
                )
                if (state.liveLinks < YggPeerReserve.TARGET_LINKS && refresh == null && now >= nextRefreshAt) {
                    nextRefreshAt = now + DIRECTORY_RETRY_MS
                    refresh = async(Dispatchers.IO) { directory.refresh() }
                }
            }
            publishStatus(myGeneration, state, if (refresh != null) "обновляется" else source, reserve.size, refresh != null)
            delay(STATUS_PERIOD_MS)
        }
    }

    private fun mutatePeer(myGeneration: Int, uri: String, add: Boolean): Boolean =
        synchronized(lifecycleLock) {
            if (myGeneration != generation || !running) return@synchronized false
            runCatching {
                if (add) YggNativeCoreBridge.addPeer(AutoConfig.PROFILE_ID, uri).ok
                else YggNativeCoreBridge.removePeer(AutoConfig.PROFILE_ID, uri).ok
            }.getOrDefault(false)
        }

    private fun readCoreState() = runCatching {
        YggNativeCoreBridge.readMeshState(AutoConfig.PROFILE_ID, includeListeners = false)
    }.getOrNull()

    private fun publishStatus(myGeneration: Int, state: YggNativeCoreBridge.CoreMeshState?, source: String, reserve: Int, refreshing: Boolean) {
        synchronized(lifecycleLock) {
            if (myGeneration != generation || !running) return
            _status.value = if (state?.available != true) TransportStatus(name, false, "Состояние ядра недоступно")
            else TransportStatus(
                name = name,
                available = state.liveLinks > 0 || state.sessionCount > 0,
                detail = "Подтверждено: ${state.liveLinks} • резерв: $reserve • каталог: $source",
                peers = state.liveLinks,
                probing = state.liveLinks == 0 && (refreshing || reserve > 0),
                latencyMs = state.livePeers.values.filter { it > 0 }.minOrNull(),
            )
        }
    }

    override suspend fun send(frame: ChatFrame): Boolean {
        if (!YggNativeCoreBridge.isNativeLibraryLoaded) return false
        val payload = runCatching {
            ChatProtocol.encode(frame).toByteArray(Charsets.UTF_8)
        }.getOrNull() ?: return false

        val targets = targets(frame)
        if (targets.isEmpty()) return false // доставку не придумываем

        val delivered = AtomicBoolean(false)
        withContext(Dispatchers.IO) {
            for (target in targets) {
                val result = runCatching {
                    YggNativeCoreBridge.sendOverlay(AutoConfig.PROFILE_ID, target, payload)
                }.getOrNull()
                if (result?.ok == true) delivered.set(true)
            }
        }
        return delivered.get()
    }

    override fun stop() {
        synchronized(lifecycleLock) {
            generation++
            running = false
            scope.cancel()
            scope = newScope()
            runCatching { YggNativeCoreBridge.stopCore(AutoConfig.PROFILE_ID) }
            synchronized(this) { routes.clear() }
            _status.value = TransportStatus(name, false, "транспорт остановлен")
        }
    }

    private fun decodeBase64(value: String): ByteArray? =
        try {
            Base64.getDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            try {
                Base64.getMimeDecoder().decode(value)
            } catch (_: IllegalArgumentException) {
                try {
                    Base64.getUrlDecoder().decode(value)
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        }

    private companion object {
        const val MAX_TRACKED_SENDERS = 512
        const val STATUS_PERIOD_MS = 2_500L
        const val DIRECTORY_RETRY_MS = 5 * 60_000L
        const val DIRECTORY_RETENTION_MS = 60 * 60_000L
    }
}
