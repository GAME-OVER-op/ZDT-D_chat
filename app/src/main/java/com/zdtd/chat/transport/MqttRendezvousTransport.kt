package com.zdtd.chat.transport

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
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Rendezvous-транспорт: публичный MQTT-брокер как общая почтовая доска сообщества.
 *
 * Yggdrasil-узел не знает открытых ключей других участников, пока кто-то не пришлёт кадр.
 * Здесь кадры (уже подписанные Ed25519) публикуются в общую тему комнаты, поэтому два
 * устройства в разных странах находят друг друга без ручного обмена QR-кодами и без сервера
 * проекта. Брокер видит только подписанные кадры, а не секреты пользователя.
 */
class MqttRendezvousTransport : ChatTransport {

    override val name = "MQTT"

    private val _incoming = MutableSharedFlow<IncomingFrame>(extraBufferCapacity = 256)
    override val incoming: Flow<IncomingFrame> = _incoming

    private val _status = MutableStateFlow(TransportStatus(name, false, "не запущен"))
    override val status: Flow<TransportStatus> = _status

    @Volatile private var socket: Socket? = null
    @Volatile private var running = false
    @Volatile private var generation = 0
    private var scope: CoroutineScope = newScope()
    private var workJob: Job? = null

    /** Ошибки считаются отдельно по каждому брокеру и сбрасываются после удачного CONNACK. */
    private val brokerFailures = IntArray(MqttBrokerPolicy.BROKERS.size)
    private val outbox = MqttOutbox()

    private val clientId = "zdtd-" + UUID.randomUUID().toString().replace("-", "").take(20)
    private val sentIds = object : LinkedHashMap<String, Boolean>(2048) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 2048
    }

    private fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun start() {
        if (running) return
        val myGeneration = ++generation
        running = true
        brokerFailures.fill(0)
        workJob = scope.launch { connectionLoop(myGeneration) }
    }

    private suspend fun connectionLoop(myGeneration: Int) {
        var brokerIndex = 0
        while (currentCoroutineContext().isActive && myGeneration == generation) {
            val broker = MqttBrokerPolicy.BROKERS[brokerIndex]
            var opened: Socket? = null
            try {
                val active = openSocket(broker).also { opened = it }
                if (myGeneration != generation || !currentCoroutineContext().isActive) {
                    closeSocket(active)
                    return
                }
                active.soTimeout = READ_TIMEOUT_MS
                active.getOutputStream().write(MqttCodec.encodeConnect(clientId, KEEP_ALIVE_S))
                active.getOutputStream().flush()
                val connack = MqttCodec.readPacket(active.getInputStream())
                if (!MqttCodec.isConnack(connack)) throw IOException("брокер отклонил CONNECT")
                brokerFailures[brokerIndex] = 0

                active.getOutputStream().write(MqttCodec.encodeSubscribe(AutoConfig.RENDEZVOUS_TOPIC))
                active.getOutputStream().flush()
                val ack = MqttCodec.readPacket(active.getInputStream())
                if (ack.type != 9 || !ack.payload.contentEquals(byteArrayOf(0, 1, 0))) throw IOException("подписка отклонена")
                if (myGeneration != generation) { closeSocket(active); return }

                socket = active
                _status.value = TransportStatus(name, true, "канал сообщества подключён")
                replayOutbox(active, myGeneration)
                readLoop(active, myGeneration)
            } catch (_: CancellationException) {
                return
            } catch (_: Throwable) {
                brokerFailures[brokerIndex]++
            } finally {
                closeSocket(opened)
                if (myGeneration == generation) {
                    if (opened != null && socket === opened) socket = null
                    _status.value = TransportStatus(name, false, "нет связи с брокером, повтор…")
                }
            }
            val delayMs = MqttBrokerPolicy.backoffMs(brokerFailures[brokerIndex])
            brokerIndex = MqttBrokerPolicy.nextIndex(brokerIndex, MqttBrokerPolicy.BROKERS.size)
            delay(delayMs)
        }
    }

    private suspend fun readLoop(active: Socket, myGeneration: Int) {
        var lastPingMs = android.os.SystemClock.elapsedRealtime()
        while (currentCoroutineContext().isActive && myGeneration == generation && !active.isClosed) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastPingMs >= PING_PERIOD_MS) {
                lastPingMs = now
                val pingWritten = try {
                    synchronized(active) {
                        active.getOutputStream().write(MqttCodec.encodePing())
                        active.getOutputStream().flush()
                    }
                    true
                } catch (_: Throwable) {
                    false
                }
                if (!pingWritten) {
                    invalidate(active)
                    return
                }
            }
            val packet = try {
                MqttCodec.readPacket(active.getInputStream())
            } catch (_: java.net.SocketTimeoutException) {
                continue
            }
            if (packet.type == 0xD) continue // PINGRESP
            val published = MqttCodec.parsePublish(packet) ?: continue
            if (published.first != AutoConfig.RENDEZVOUS_TOPIC) continue
            val text = String(published.second, Charsets.UTF_8)
            val frame = ChatProtocol.decode(text, AutoConfig.ROOM_ID) ?: continue
            if (frame.id.isBlank() || synchronized(sentIds) { sentIds.containsKey(frame.id) }) continue
            _incoming.emit(IncomingFrame(frame, name))
        }
    }

    override suspend fun send(frame: ChatFrame): Boolean {
        val payload = runCatching { ChatProtocol.encode(frame).toByteArray(Charsets.UTF_8) }.getOrNull()
            ?: return false
        val active = socket
        if (active == null || active.isClosed) {
            outbox.add(frame.id, payload)
            return false
        }
        val written = synchronized(active) {
            try {
                active.getOutputStream().write(MqttCodec.encodePublish(AutoConfig.RENDEZVOUS_TOPIC, payload))
                active.getOutputStream().flush()
                true
            } catch (_: Throwable) {
                false
            }
        }
        if (!written) {
            // Ошибка записи означает битое соединение: его нужно закрыть и переподключиться.
            // Кадр остаётся в очереди, но send() честно возвращает false.
            outbox.add(frame.id, payload)
            synchronized(sentIds) { sentIds.remove(frame.id) }
            invalidate(active)
            return false
        }
        synchronized(sentIds) { sentIds[frame.id] = true }
        return true
    }

    /** Повторная отправка очереди после подписки; при неудаче соединение считается битым. */
    private fun replayOutbox(active: Socket, myGeneration: Int) {
        val pending = outbox.drain()
        var index = 0
        while (index < pending.size) {
            if (myGeneration != generation || active.isClosed) {
                requeue(pending, index, myGeneration)
                throw IOException("соединение закрыто во время повторной отправки")
            }
            val frame = pending[index]
            val written = try {
                synchronized(active) {
                    active.getOutputStream().write(MqttCodec.encodePublish(AutoConfig.RENDEZVOUS_TOPIC, frame.payload))
                    active.getOutputStream().flush()
                }
                true
            } catch (_: Throwable) {
                false
            }
            if (!written) {
                requeue(pending, index, myGeneration)
                throw IOException("повторная отправка кадров не удалась")
            }
            synchronized(sentIds) { sentIds[frame.id] = true }
            index++
        }
    }

    private fun requeue(pending: List<MqttPendingFrame>, from: Int, myGeneration: Int) {
        if (myGeneration != generation) return
        for (i in from until pending.size) outbox.add(pending[i].id, pending[i].payload)
    }

    /** Закрыть сокет и дать connectionLoop переподключиться без смены generation. */
    private fun invalidate(active: Socket) {
        closeSocket(active)
        if (socket === active) socket = null
        if (running) _status.value = TransportStatus(name, false, "соединение потеряно, переподключение…")
    }

    override fun stop() {
        generation++
        running = false
        workJob?.cancel()
        workJob = null
        closeSocket(socket)
        socket = null
        scope.cancel()
        scope = newScope()
        synchronized(sentIds) { sentIds.clear() }
        outbox.clear()
        _status.value = TransportStatus(name, false, "транспорт остановлен")
    }

    private fun openSocket(broker: MqttBroker): Socket {
        val plain = Socket()
        try {
            plain.soTimeout = CONNECT_TIMEOUT_MS
            plain.connect(InetSocketAddress(broker.host, broker.port), CONNECT_TIMEOUT_MS)
        } catch (failure: IOException) { closeSocket(plain); throw failure }
        if (!broker.tls) return plain
        val secure = try {
            ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(
                plain, broker.host, broker.port, true
            ) as SSLSocket).apply {
                sslParameters = sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                startHandshake()
            }
        } catch (_: Throwable) {
            runCatching { plain.close() }
            throw IOException("TLS не удался")
        }
        return secure
    }

    private fun closeSocket(active: Socket?) {
        runCatching { active?.close() }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 5_000
        const val PING_PERIOD_MS = 20_000L
        const val KEEP_ALIVE_S = 60
    }
}
