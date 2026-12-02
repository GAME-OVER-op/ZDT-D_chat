package com.zdtd.chat.core

internal enum class CallAction { INVITE, RINGING, ACCEPT, BUSY, END, JOIN, LEAVE, OFFER, ANSWER, ICE }

internal data class CallIce(val mid: String, val index: Int, val value: String) {
    fun encode(): String = FieldCodec.encode(listOf(mid, index.toString(), value))

    companion object {
        fun decode(raw: String): CallIce? {
            if (raw.length > 1_000) return null
            val (mid, line, value) = FieldCodec.decode(raw, 3) ?: return null
            val index = line.toIntOrNull() ?: return null
            if (index !in 0..1 || mid.length > 32 || mid.any { !it.isLetterOrDigit() && it != '-' && it != '_' }) return null
            if (value.length !in 1..640 || value.any { it.code !in 32..126 }) return null
            val parts = value.split(' ')
            if (!value.startsWith("candidate:") || parts.size < 8 ||
                parts[5].toIntOrNull()?.let { it in 1..65_535 } != true || parts[6] != "typ" || parts[7] !in setOf("host", "srflx", "prflx")) return null
            when (parts[2].lowercase()) {
                "udp" -> Unit
                "tcp" -> {
                    val mode = parts.drop(8).chunked(2).singleOrNull { it.first() == "tcptype" }?.getOrNull(1)
                    if (mode !in setOf("active", "passive", "so")) return null
                }
                else -> return null
            }
            return CallIce(mid, index, value)
        }
    }
}

internal data class CallSignal(
    val scope: String,
    val call: String,
    val member: String,
    val target: String,
    val action: CallAction,
    val sdp: String = "",
) {
    val group get() = scope != PRIVATE_SCOPE

    companion object {
        const val TYPE = "CALL"
        const val PRIVATE_SCOPE = "private"
        private const val DOMAIN = "call-control-v1"
        const val MAX_SDP = 12_000
        private val room = Regex("room-[0-9a-f]{64}")

        fun validScope(scope: String) = scope == PRIVATE_SCOPE || room.matches(scope)
        fun validTime(time: Long, now: Long) = time in (now - 45_000)..(now + 30_000)

        fun open(frame: ChatFrame, keyFor: (String, String) -> ByteArray?): CallSignal? {
            if (frame.type != TYPE) return null
            val (scope, payload) = FieldCodec.decode(frame.text, 2) ?: return null
            if (!validScope(scope) || (scope == PRIVATE_SCOPE && frame.toKeyHex.isEmpty())) return null
            val key = keyFor(scope, frame.fromKeyHex) ?: return null
            val raw = ConversationCipher.open(payload, key) ?: return null
            val fields = FieldCodec.decode(raw, 9) ?: return null
            if (fields[0] != DOMAIN || fields[1] != scope || fields[2] != frame.fromKeyHex || fields[3] != frame.toKeyHex) return null
            val action = CallAction.entries.firstOrNull { it.name == fields[4] } ?: return null
            val signal = CallSignal(scope, fields[5], fields[6], fields[7], action, fields[8])
            return signal.takeIf { it.valid(frame.toKeyHex) }
        }

        /** One deterministic offerer per pair in a room; removes offer glare. */
        fun offersInRoom(self: String, peer: String) = self < peer
    }

    fun seal(author: String, recipient: String, key: ByteArray): String? {
        if (!valid(recipient)) return null
        val raw = FieldCodec.encode(listOf(DOMAIN, scope, author, recipient, action.name, call, member, target, sdp))
        return FieldCodec.encode(listOf(scope, ConversationCipher.seal(raw, key)))
    }

    private fun valid(recipient: String): Boolean {
        if (!validScope(scope) || !ConversationKeySync.validNonce(member)) return false
        if (group && call != scope) return false
        if (!group && !ConversationKeySync.validNonce(call)) return false
        val presence = action == CallAction.JOIN || action == CallAction.LEAVE
        if (presence) return group && recipient.isEmpty() && target.isEmpty() && sdp.isEmpty()
        if (recipient.isEmpty()) return false
        val description = action == CallAction.OFFER || action == CallAction.ANSWER
        if (group && !description && action != CallAction.ICE) return false
        return when (action) {
            CallAction.INVITE -> target.isEmpty() && sdp.isEmpty()
            CallAction.END -> (target.isEmpty() || ConversationKeySync.validNonce(target)) && sdp.isEmpty()
            CallAction.ICE -> ConversationKeySync.validNonce(target) && CallIce.decode(sdp) != null
            CallAction.OFFER, CallAction.ANSWER -> ConversationKeySync.validNonce(target) &&
                secureDescription(sdp)
            else -> ConversationKeySync.validNonce(target) && sdp.isEmpty()
        }
    }

    private fun secureDescription(sdp: String): Boolean {
        if (sdp.length !in 1..MAX_SDP || !sdp.startsWith("v=0")) return false
        val lines = sdp.lineSequence().map { it.trimEnd('\r') }.toList()
        if (lines.any { it.startsWith("a=crypto:") || (it.startsWith("a=candidate:") &&
                CallIce.decode(CallIce("", 0, it.removePrefix("a=")).encode()) == null) } ||
            lines.none { it.startsWith("a=fingerprint:sha-256 ") }) return false
        val tracks = lines.filter { it.startsWith("m=") }
        return tracks.size in 1..2 && tracks.any { it.startsWith("m=audio ") } && tracks.all { line ->
            val parts = line.split(' ', limit = 4)
            parts.size == 4 && parts[0] in setOf("m=audio", "m=video") && parts[2] in setOf("UDP/TLS/RTP/SAVPF", "TCP/TLS/RTP/SAVPF")
        } && (group || tracks.none { it.startsWith("m=video ") })
    }
}
