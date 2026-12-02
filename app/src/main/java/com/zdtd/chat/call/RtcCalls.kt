package com.zdtd.chat.call

import android.content.Context
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.SystemClock
import com.zdtd.chat.core.CallAction
import com.zdtd.chat.core.CallIce
import com.zdtd.chat.core.CallSignal
import com.zdtd.chat.core.ChatProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.VideoTrack

internal enum class CallPhase { INCOMING, DIALING, RINGING, JOINED, ENDED }

internal data class CallParticipant(val key: String, val link: RtcLink, val video: VideoTrack?)
internal data class CallUi(
    val call: String, val title: String, val group: Boolean, val phase: CallPhase,
    val participants: List<CallParticipant> = emptyList(),
    val muted: Boolean = false, val speaker: Boolean = false,
    val localVideo: VideoTrack? = null, val egl: EglBase.Context? = null, val note: String = "",
)

/** All state and PeerConnection operations are serialized on the main dispatcher. */
internal class RtcCalls(
    private val context: Context,
    private val scope: CoroutineScope,
    private val self: String,
    private val titleFor: (String, Boolean) -> String,
    private val send: (String, CallSignal) -> Unit,
    private val mediaFactory: ((Boolean) -> CallMedia)? = null,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val playRingtone: Boolean = true,
) {
    private class Participant(val key: String, val tag: String, var seen: Long, val offers: Boolean) {
        var link: CallLink? = null
        var lastDescription: CallSignal? = null
        val candidates = LinkedHashSet<CallIce>()
        var answerSeen = false
        var state = RtcLink.CHECKING
        var disconnectedAt: Long? = null
        var video: VideoTrack? = null
    }

    private class Session(
        val channel: String, val call: String, val tag: String, val peer: String?,
        val title: String, val initiated: Boolean, var phase: CallPhase, var since: Long,
    ) {
        val group = peer == null
        val participants = LinkedHashMap<String, Participant>()
        val left = LinkedHashSet<Pair<String, String>>()
        var remoteTag: String? = null
        var muted = false
        var speaker = group
        var camera = false
        var media: CallMedia? = null
        var note = ""
        var wasConnected = false
    }

    private val _state = MutableStateFlow<CallUi?>(null)
    val state = _state.asStateFlow()
    private var current: Session? = null
    private var ticker: Job? = null
    private var ringtone: Ringtone? = null
    private var visible = false
    private val completed = LinkedHashMap<String, Long>()

    fun foreground(on: Boolean) {
        visible = on
        if (!on) finish("Вызов завершён при выходе из приложения", notify = true)
    }

    fun startPrivate(peer: String) {
        if (!visible || current != null) return
        val s = Session(CallSignal.PRIVATE_SCOPE, ChatProtocol.newId(), ChatProtocol.newId(), peer,
            titleFor(peer, false), true, CallPhase.DIALING, now())
        install(s)
        emit(s, peer, CallAction.INVITE)
    }

    fun join(room: String) {
        if (!visible || current != null) return
        val s = Session(room, room, ChatProtocol.newId(), null, titleFor(room, true), true, CallPhase.JOINED, now())
        install(s)
        if (openMedia(s)) emit(s, "", CallAction.JOIN)
    }

    fun accept() {
        val s = current ?: return
        val peer = s.peer ?: return
        val tag = s.remoteTag ?: return
        if (!visible || s.phase != CallPhase.INCOMING) return
        stopRingtone()
        s.phase = CallPhase.JOINED
        s.since = now()
        if (openMedia(s)) {
            addParticipant(s, peer, tag, offers = false)
            if (current === s) emit(s, peer, CallAction.ACCEPT, tag)
        }
    }

    fun hangUp() = finish("Вызов завершён", notify = true)
    fun dismiss() { if (current == null) _state.value = null }

    fun toggleMute() {
        val s = current ?: return
        val media = s.media ?: return
        s.muted = !s.muted
        media.mute(s.muted)
        publish(s)
    }

    fun toggleSpeaker() {
        val s = current ?: return
        val media = s.media ?: return
        s.speaker = !s.speaker
        media.speaker(s.speaker)
        publish(s)
    }

    fun toggleCamera() {
        val s = current?.takeIf { it.group } ?: return
        val media = s.media ?: return
        val enabled = !s.camera
        if (media.camera(enabled)) { s.camera = enabled; s.note = "" }
        else s.note = "Не удалось открыть камеру"
        publish(s)
    }

    fun receive(author: String, signal: CallSignal) {
        if (!visible || author == self) return
        if (signal.action == CallAction.INVITE) {
            val old = current
            if (old?.call == signal.call && old.peer == author && old.remoteTag == signal.member) {
                emit(old, author, if (old.phase == CallPhase.JOINED) CallAction.ACCEPT else CallAction.RINGING, signal.member)
                return
            }
            if (completed.containsKey(signal.call)) return
            if (old != null) {
                // Simultaneous calls between the same pair keep the lower signing identity's offer.
                if (old.peer != author || !old.initiated || old.phase == CallPhase.JOINED) {
                    send(author, CallSignal(signal.scope, signal.call, ChatProtocol.newId(), signal.member, CallAction.BUSY))
                    return
                }
                if (self < author) return
                finish("", notify = false)
            }
            val s = Session(CallSignal.PRIVATE_SCOPE, signal.call, ChatProtocol.newId(), author,
                titleFor(author, false), false, CallPhase.INCOMING, now())
            s.remoteTag = signal.member
            install(s)
            emit(s, author, CallAction.RINGING, signal.member)
            if (playRingtone) runCatching {
                ringtone = RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                ringtone?.play()
            }
            return
        }

        val s = current ?: return
        if (s.call != signal.call || s.channel != signal.scope) return
        if (s.group) receiveGroup(s, author, signal) else {
            val cancelBeforeAnswer = signal.action == CallAction.END && signal.target.isEmpty() && s.phase == CallPhase.INCOMING
            if (s.peer != author || (!cancelBeforeAnswer && signal.target != s.tag) || (s.remoteTag != null && signal.member != s.remoteTag)) return
            when (signal.action) {
                CallAction.RINGING -> if (s.phase == CallPhase.DIALING || s.phase == CallPhase.RINGING) {
                    s.remoteTag = signal.member
                    s.phase = CallPhase.RINGING
                    publish(s)
                }
                CallAction.ACCEPT -> if (s.initiated && (s.phase == CallPhase.DIALING || s.phase == CallPhase.RINGING)) {
                    s.remoteTag = signal.member
                    s.phase = CallPhase.JOINED
                    s.since = now()
                    if (openMedia(s)) addParticipant(s, author, signal.member, offers = true)?.link?.offer()
                }
                CallAction.END -> finish(if (s.phase == CallPhase.JOINED) "Собеседник завершил вызов" else "Вызов отклонён", notify = false)
                CallAction.BUSY -> if (s.initiated && s.phase != CallPhase.JOINED) finish("Собеседник занят", notify = false)
                CallAction.OFFER, CallAction.ANSWER -> if (s.phase == CallPhase.JOINED) applyDescription(s, s.participants[author], signal)
                CallAction.ICE -> s.participants[author]?.let { receiveIce(it, signal) }
                else -> Unit
            }
        }
    }

    private fun receiveGroup(s: Session, author: String, signal: CallSignal) {
        if ((author to signal.member) in s.left) return
        if (signal.action != CallAction.JOIN && signal.action != CallAction.LEAVE && signal.target != s.tag) return
        val existing = s.participants[author]
        when (signal.action) {
            CallAction.JOIN -> {
                if (existing?.tag == signal.member) { existing.seen = now(); return }
                if (existing != null) { removeParticipant(s, author); rememberDeparture(s, author, existing.tag) }
                val member = addParticipant(s, author, signal.member, CallSignal.offersInRoom(self, author)) ?: return
                emit(s, "", CallAction.JOIN)
                if (member.offers) member.link?.offer()
            }
            CallAction.LEAVE -> {
                rememberDeparture(s, author, signal.member)
                if (existing?.tag == signal.member) removeParticipant(s, author)
            }
            CallAction.OFFER -> {
                if (CallSignal.offersInRoom(self, author) || (existing != null && existing.tag != signal.member)) return
                val p = existing ?: addParticipant(s, author, signal.member, false)
                applyDescription(s, p, signal)
            }
            CallAction.ANSWER -> if (existing?.tag == signal.member) applyDescription(s, existing, signal)
            CallAction.ICE -> if (existing?.tag == signal.member) receiveIce(existing, signal)
            else -> Unit
        }
    }

    private fun receiveIce(participant: Participant, signal: CallSignal) {
        if (participant.tag != signal.member) return
        CallIce.decode(signal.sdp)?.let { participant.link?.receiveIce(it) }
    }

    private fun applyDescription(s: Session, p: Participant?, value: CallSignal) {
        if (p == null || p.tag != value.member || p.offers != (value.action == CallAction.ANSWER)) return
        p.seen = now()
        if (p.offers) {
            if (!p.answerSeen) { p.answerSeen = true; p.link?.receiveAnswer(value.sdp) }
        } else {
            p.link?.receiveOffer(value.sdp)
            p.lastDescription?.let { send(p.key, it) }
        }
        publish(s)
    }

    private fun openMedia(s: Session): Boolean {
        val media = runCatching {
            mediaFactory?.invoke(s.group) ?: RtcMedia(context.applicationContext, s.group) { block ->
                scope.launch(Dispatchers.Main) { block() }
            }
        }.getOrNull()
        if (media == null) { finish("Не получилось открыть аудиоканал", notify = true); return false }
        s.media = media
        publish(s)
        return true
    }

    private fun addParticipant(s: Session, peer: String, remoteTag: String, offers: Boolean): Participant? {
        if (s.participants.size >= MAX_REMOTE) return null
        val p = Participant(peer, remoteTag, now(), offers)
        s.participants[peer] = p
        fun active() = current === s && s.participants[peer] === p
        p.link = runCatching {
            s.media?.link(description = { answer, sdp ->
                if (active()) {
                    if (sdp.length > CallSignal.MAX_SDP) {
                        p.state = RtcLink.FAILED
                        s.note = "Слишком длинное описание соединения"
                        publish(s)
                    } else {
                        val message = CallSignal(s.channel, s.call, s.tag, p.tag, if (answer) CallAction.ANSWER else CallAction.OFFER, sdp)
                        p.lastDescription = message
                        send(peer, message)
                        p.candidates.forEach { sendIce(s, p, it) }
                    }
                }
            }, ice = { candidate ->
                if (active() && addIceCandidate(p.candidates, candidate) && p.lastDescription != null) sendIce(s, p, candidate)
            }, status = { link ->
                if (active()) {
                    p.state = link
                    if (link == RtcLink.DISCONNECTED) { if (p.disconnectedAt == null) p.disconnectedAt = now() }
                    else if (link == RtcLink.CONNECTED) p.disconnectedAt = null
                    if (link == RtcLink.CONNECTED) { s.wasConnected = true; s.note = "" }
                    if (link == RtcLink.FAILED && !s.group) finish("Не найден прямой маршрут UDP или TCP. Сервер ретрансляции звонков не настроен.", notify = true)
                    else publish(s)
                }
            }, video = { track -> if (active()) { p.video = track; publish(s) } })
        }.getOrNull()
        if (p.link == null) {
            p.state = RtcLink.FAILED
            if (!s.group) finish("Не удалось создать канал WebRTC", notify = true)
        }
        publish(s)
        return p
    }

    private fun install(s: Session) {
        current = s
        publish(s)
        ticker?.cancel()
        ticker = scope.launch(Dispatchers.Main.immediate) {
            while (current === s) { delay(2_500); if (current === s) tick(s) }
        }
    }

    private fun tick(s: Session) {
        val clock = now()
        if (s.group) {
            for (p in s.participants.values.toList()) if (clock - p.seen > 18_000) removeParticipant(s, p.key)
            emit(s, "", CallAction.JOIN)
        } else {
            val peer = checkNotNull(s.peer)
            if (s.participants[peer]?.disconnectedAt?.let { clock - it > 15_000 } == true) {
                finish("Прямое соединение потеряно", notify = true)
                return
            }
            if (!s.wasConnected && clock - s.since > 44_000) {
                finish(if (s.phase == CallPhase.JOINED) "Не найден прямой маршрут UDP или TCP. Сервер ретрансляции звонков не настроен."
                    else "Собеседник не ответил", notify = true)
                return
            }
            if (s.phase == CallPhase.DIALING || s.phase == CallPhase.RINGING) emit(s, peer, CallAction.INVITE)
            if (s.phase == CallPhase.JOINED && !s.initiated && s.participants[peer]?.lastDescription == null) {
                s.remoteTag?.let { emit(s, peer, CallAction.ACCEPT, it) }
            }
        }
        for (p in s.participants.values) {
            if (p.state == RtcLink.CHECKING || p.state == RtcLink.DISCONNECTED) {
                if (!p.offers || !p.answerSeen) p.lastDescription?.let { send(p.key, it) }
                if (p.lastDescription != null) p.candidates.forEach { sendIce(s, p, it) }
            }
        }
    }

    private fun sendIce(s: Session, p: Participant, ice: CallIce) {
        send(p.key, CallSignal(s.channel, s.call, s.tag, p.tag, CallAction.ICE, ice.encode()))
    }

    private fun addIceCandidate(candidates: MutableSet<CallIce>, ice: CallIce): Boolean {
        if (CallIce.decode(ice.encode()) == null) return false
        // Reserve slots for server-reflexive or TCP candidates that arrive after LAN candidates.
        fun family(candidate: CallIce) = candidate.value.split(' ', limit = 9).let { parts ->
            if (parts[2].equals("tcp", ignoreCase = true)) "tcp" else if (parts[7] == "host") "udp-host" else "udp-reflexive"
        }
        val type = family(ice)
        val limit = if (type == "tcp") 8 else 6
        return candidates.count { family(it) == type } < limit && candidates.add(ice)
    }

    private fun emit(s: Session, peer: String, kind: CallAction, target: String = "") {
        send(peer, CallSignal(s.channel, s.call, s.tag, target, kind))
    }

    private fun rememberDeparture(s: Session, peer: String, tag: String) {
        if (s.left.size >= 32) s.left.remove(s.left.first())
        s.left += peer to tag
    }

    private fun removeParticipant(s: Session, peer: String) {
        val departed = s.participants.remove(peer) ?: return
        publish(s)
        departed.link?.close()
    }

    private fun publish(s: Session) {
        if (current !== s) return
        _state.value = CallUi(s.call, s.title, s.group, s.phase,
            s.participants.values.map { CallParticipant(it.key, it.state, it.video) },
            s.muted, s.speaker, s.media?.localVideo?.takeIf { s.camera }, s.media?.eglContext, s.note)
    }

    private fun finish(note: String, notify: Boolean) {
        val s = current ?: return
        current = null
        ticker?.cancel(); ticker = null
        stopRingtone()
        if (!s.group) {
            completed.entries.removeIf { now() - it.value > 90_000 }
            if (completed.size >= 32) completed.remove(completed.keys.first())
            completed[s.call] = now()
        }
        if (notify) {
            val target = s.remoteTag.orEmpty()
            val peer = s.peer.orEmpty()
            val event = if (s.group) CallAction.LEAVE else CallAction.END
            // Before RINGING we don't know the receiver's instance. An empty target in
            // END is allowed only for the original caller cancelling its pending invitation.
            val ended = CallSignal(s.channel, s.call, s.tag, target, event)
            send(peer, ended)
            scope.launch(Dispatchers.Main.immediate) {
                repeat(2) { delay(650); send(peer, ended) }
            }
        }
        _state.value = if (note.isEmpty()) null else CallUi(s.call, s.title, s.group, CallPhase.ENDED, note = note)
        s.participants.values.forEach { runCatching { it.link?.close() } }
        runCatching { s.media?.close() }
    }

    private fun stopRingtone() { runCatching { ringtone?.stop() }; ringtone = null }

    private companion object { const val MAX_REMOTE = 3 }
}
