package com.zdtd.chat.transport

import android.content.Context
import android.net.wifi.WifiManager
import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.ChatFrame
import com.zdtd.chat.core.ChatProtocol
import com.zdtd.chat.core.ChatTransport
import com.zdtd.chat.core.IncomingFrame
import com.zdtd.chat.core.TransportStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap

/** Широковещательный LAN-транспорт: один сокет на AutoConfig.LAN_PORT, без настроек. */
class LanMeshTransport(context: Context? = null) : ChatTransport {
    override val name = "LAN"

    private val _incoming = MutableSharedFlow<IncomingFrame>(
        extraBufferCapacity = 256
    )
    override val incoming: Flow<IncomingFrame> = _incoming

    private val _status = MutableStateFlow(TransportStatus(name, false, "сокет закрыт"))
    override val status: Flow<TransportStatus> = _status

    /** IPv4 -> время последнего корректного кадра. */
    private val lastSeen = ConcurrentHashMap<String, Long>()

    /** Идентификаторы собственных кадров, чтобы не подхватывать широковещательный эхо-приём. */
    private val sentFrameIds = ConcurrentHashMap<String, Long>()

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var running: Boolean = false
    @Volatile private var scope: CoroutineScope = newScope()
    @Volatile private var readerJob: Job? = null
    @Volatile private var statusJob: Job? = null
    @Volatile private var generation: Int = 0
    private val wifi = context?.applicationContext?.getSystemService(WifiManager::class.java)
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var broadcastTargets: Set<InetAddress> = emptySet()
    @Volatile private var multicastJoined = false
    private val group = InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 1))
    private val limitedBroadcast = InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1))

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun start() {
        if (running) return
        val myGeneration = generation
        val opened = withContext(Dispatchers.IO) {
            runCatching {
                MulticastSocket(null).apply {
                    // Флаги нужно выставить до bind(), иначе reuseAddress не подействует.
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(AutoConfig.LAN_PORT))
                }
            }.getOrElse { error ->
                _status.value = TransportStatus(
                    name,
                    false,
                    "не удалось открыть сокет: ${error.message ?: error.javaClass.simpleName}"
                )
                null
            }
        } ?: return

        if (myGeneration != generation || !currentCoroutineContext().isActive) {
            runCatching { opened.close() }
            return
        }
        socket = opened
        running = true
        multicastLock = runCatching { wifi?.createMulticastLock("ZDT Chat LAN")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        publishStatus()
        readerJob = scope.launch { readLoop(opened) }
        statusJob = scope.launch { statusLoop(opened) }
    }

    private suspend fun readLoop(active: DatagramSocket) {
        val buffer = ByteArray(65_507)
        val packet = DatagramPacket(buffer, buffer.size)
        while (currentCoroutineContext().isActive) {
            try {
                receiveLanDatagram(active, packet, buffer.size)
                val raw = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                val frame = runCatching {
                    ChatProtocol.decode(raw, AutoConfig.ROOM_ID)
                }.getOrNull() ?: continue
                if (frame.id.isNotBlank() && sentFrameIds.containsKey(frame.id)) continue

                val address = packet.address
                if (address is Inet4Address) {
                    val ip = address.hostAddress
                    if (!ip.isNullOrBlank()) lastSeen[ip] = System.currentTimeMillis()
                }
                _incoming.emit(IncomingFrame(frame, name))
                publishStatus()
            } catch (closed: SocketException) {
                if (active.isClosed) break
                delay(500)
            } catch (_: IOException) {
                delay(500)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                delay(200)
            }
        }
    }

    private suspend fun statusLoop(active: MulticastSocket) {
        val joined = HashSet<String>()
        while (currentCoroutineContext().isActive) {
            val interfaces = runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList()?.filter { it.isUp && !it.isLoopback }.orEmpty()
            }.getOrDefault(emptyList())
            broadcastTargets = interfaces.flatMap { iface -> iface.interfaceAddresses.mapNotNull { it.broadcast } }.toSet()
            joined.retainAll(interfaces.mapTo(HashSet()) { it.name })
            for (iface in interfaces) {
                if (iface.name !in joined && runCatching {
                    iface.supportsMulticast() && iface.interfaceAddresses.any { it.address is Inet4Address } &&
                        run { active.joinGroup(InetSocketAddress(group, AutoConfig.LAN_PORT), iface); true }
                }.getOrDefault(false)) joined += iface.name
            }
            multicastJoined = joined.isNotEmpty()
            publishStatus()
            delay(AutoConfig.LAN_DISCOVERY_PERIOD_MS)
        }
    }

    private fun publishStatus() {
        val open = socket?.isClosed == false && (broadcastTargets.isNotEmpty() || multicastJoined)
        val now = System.currentTimeMillis()
        lastSeen.entries.removeIf { now - it.value > AutoConfig.PEER_TIMEOUT_MS }
        pruneSentIds(now)
        _status.value = TransportStatus(
            name = name,
            available = open,
            detail = when {
                open -> "локальное обнаружение"
                socket?.isClosed == false -> "нет локального интерфейса"
                else -> "сокет закрыт"
            },
            peers = if (open) lastSeen.size else 0
        )
    }

    override suspend fun send(frame: ChatFrame): Boolean {
        val active = socket ?: return false
        if (active.isClosed) return false
        val bytes = runCatching {
            ChatProtocol.encode(frame).toByteArray(Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.size <= 65_507 } ?: return false
        if (frame.id.isNotBlank()) sentFrameIds[frame.id] = System.currentTimeMillis()

        return withContext(Dispatchers.IO) {
            var sent = false
            for (target in broadcastTargets + limitedBroadcast + group) {
                if (runCatching { active.send(DatagramPacket(bytes, bytes.size, target, AutoConfig.LAN_PORT)) }.isSuccess) sent = true
            }
            sent
        }
    }

    private fun pruneSentIds(now: Long) {
        sentFrameIds.entries.removeIf { now - it.value > AutoConfig.PEER_TIMEOUT_MS }
        if (sentFrameIds.size > MAX_TRACKED_IDS) {
            sentFrameIds.entries.sortedBy { it.value }
                .take(sentFrameIds.size - MAX_TRACKED_IDS)
                .forEach { sentFrameIds.remove(it.key) }
        }
    }

    override fun stop() {
        generation++
        running = false
        scope.cancel()
        scope = newScope()
        readerJob = null
        statusJob = null
        runCatching { multicastLock?.release() }
        multicastLock = null
        broadcastTargets = emptySet()
        multicastJoined = false
        runCatching { socket?.close() }
        socket = null
        lastSeen.clear()
        sentFrameIds.clear()
        _status.value = TransportStatus(name, false, "сокет закрыт")
    }

    private companion object {
        const val MAX_TRACKED_IDS = 512
    }
}

internal fun receiveLanDatagram(socket: DatagramSocket, packet: DatagramPacket, capacity: Int) {
    packet.length = capacity
    socket.receive(packet)
}
