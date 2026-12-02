package com.zdtd.chat.core

import java.util.Base64

internal enum class ForwardLeg { REQUEST, DELIVERY, RECEIPT, RETURN }

/** One bounded hop, never a generic transport. The original signature is checked at each end. */
internal data class ForwardedFrame(val leg: ForwardLeg, val inner: ChatFrame) {
    fun encode(): String = FieldCodec.encode(listOf(leg.name, ChatProtocol.encode(inner)))

    val token: String get() = when (inner.type) {
        "ACK", ConversationKeySync.QUERY -> inner.text
        ConversationKeySync.REPLY -> FieldCodec.decode(inner.text, 2)?.first().orEmpty()
        else -> inner.id
    }

    companion object {
        const val TYPE = "RELAY"
        private const val MAX_WIRE = 24_000

        fun decode(outer: ChatFrame, now: Long): ForwardedFrame? {
            if (outer.type != TYPE || outer.toKeyHex.isEmpty() || outer.timestampMs !in now - 30_000..now + 30_000) return null
            val (name, wire) = FieldCodec.decode(outer.text, 2) ?: return null
            if (wire.length > MAX_WIRE) return null
            val leg = ForwardLeg.entries.firstOrNull { it.name == name } ?: return null
            val inner = ChatProtocol.decode(wire, outer.room) ?: return null
            if (inner.toKeyHex.isEmpty() || inner.toKeyHex == inner.fromKeyHex ||
                inner.timestampMs !in now - AutoConfig.MAX_PAST_SKEW_MS..now + AutoConfig.MAX_FUTURE_SKEW_MS) return null
            val request = leg == ForwardLeg.REQUEST || leg == ForwardLeg.DELIVERY
            if (request && !isTextFrame(inner.type) && inner.type != ConversationKeySync.QUERY) return null
            if (!request && inner.type != "ACK" && inner.type != ConversationKeySync.REPLY) return null
            if (!isTextFrame(inner.type) && inner.timestampMs !in now - 45_000..now + 30_000) return null
            val relayEntrance = leg == ForwardLeg.REQUEST || leg == ForwardLeg.RECEIPT
            if (relayEntrance && (outer.fromKeyHex != inner.fromKeyHex || outer.toKeyHex in listOf(inner.fromKeyHex, inner.toKeyHex))) return null
            if (!relayEntrance && (outer.toKeyHex != inner.toKeyHex || outer.fromKeyHex in listOf(inner.fromKeyHex, inner.toKeyHex))) return null
            if (!ChatProtocol.verify(inner)) return null
            if (isTextFrame(inner.type)) {
                val opaque = runCatching { Base64.getDecoder().decode(inner.text).size }.getOrDefault(0) >= 29
                if (!opaque || ChatContentCipher.open(inner.text) != null) return null
            }
            val value = ForwardedFrame(leg, inner)
            return value.takeIf { ConversationKeySync.validNonce(it.token) }
        }
    }
}

internal class PeerForwarding {
    private data class Trace(val from: String, val to: String, val at: Long)
    private val traces = LinkedHashMap<String, Trace>()
    private val recent = ArrayDeque<Pair<String, Long>>()

    @Synchronized
    fun allowRequest(frame: ForwardedFrame, now: Long): Boolean {
        if (frame.leg != ForwardLeg.REQUEST) return false
        traces.entries.removeAll { now - it.value.at > 120_000 }
        recent.removeAll { now - it.second >= 60_000 }
        val msg = frame.inner
        val old = traces[frame.token]
        if (old != null && (old.from != msg.fromKeyHex || old.to != msg.toKeyHex || now - old.at < 3_000)) return false
        if (recent.size >= 24 || recent.count { it.first == msg.fromKeyHex } >= 8) return false
        if (traces.size >= 96 && old == null) traces.remove(traces.keys.first())
        recent.addLast(msg.fromKeyHex to now)
        traces[frame.token] = Trace(msg.fromKeyHex, msg.toKeyHex, now)
        return true
    }

    @Synchronized
    fun acceptReceipt(frame: ForwardedFrame, now: Long): Boolean {
        if (frame.leg != ForwardLeg.RECEIPT) return false
        val trace = traces[frame.token] ?: return false
        if (now - trace.at > 120_000 || trace.from != frame.inner.toKeyHex || trace.to != frame.inner.fromKeyHex) return false
        traces.remove(frame.token)
        return true
    }
}
