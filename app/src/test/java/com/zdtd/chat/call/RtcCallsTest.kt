package com.zdtd.chat.call

import com.zdtd.chat.core.CallAction
import com.zdtd.chat.core.CallIce
import com.zdtd.chat.core.CallSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.webrtc.EglBase
import org.webrtc.VideoTrack

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RtcCallsTest {
    @Test fun privateRingingAndAcceptanceDoNotImplyAnActiveMediaConnection() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val a = "aa".repeat(32); val b = "bb".repeat(32)
            val out = ArrayDeque<Pair<String, CallSignal>>()
            val media = FakeMedia()
            val caller = RtcCalls(RuntimeEnvironment.getApplication(), backgroundScope, a, { _, _ -> "Боб" },
                { peer, signal -> out.add(peer to signal) }, mediaFactory = { media }, playRingtone = false)
            caller.foreground(true)
            caller.startPrivate(b)
            val invite = out.removeFirst().second
            val remote = "11".repeat(16)
            fun response(action: CallAction) = invite.copy(member = remote, target = invite.member, action = action)
            caller.receive("cc".repeat(32), response(CallAction.RINGING))
            assertEquals(CallPhase.DIALING, caller.state.value?.phase)
            caller.receive(b, response(CallAction.RINGING))
            assertEquals(CallPhase.RINGING, caller.state.value?.phase)
            assertEquals(0, media.links)
            caller.receive(b, response(CallAction.ACCEPT))
            assertEquals(1, media.offers)
            assertEquals(RtcLink.CHECKING, caller.state.value?.participants?.single()?.link)
            media.report?.invoke(RtcLink.CONNECTED)
            assertEquals(RtcLink.CONNECTED, caller.state.value?.participants?.single()?.link)
            caller.foreground(false)
            assertTrue(media.closed)
            assertEquals(CallPhase.ENDED, caller.state.value?.phase)
            assertTrue(out.any { it.second.action == CallAction.END })
        } finally { Dispatchers.resetMain() }
    }

    @Test fun roomHasBoundedFanoutAndIgnoreOldMembershipAfterLeave() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val self = "aa".repeat(32)
            val room = "room-" + "01".repeat(32)
            val media = FakeMedia()
            val calls = RtcCalls(RuntimeEnvironment.getApplication(), backgroundScope, self, { _, _ -> "Группа" },
                { _, _ -> }, mediaFactory = { media }, playRingtone = false)
            calls.foreground(true); calls.join(room)
            val tags = (1..4).map { it.toString().padStart(32, '0') }
            val peers = listOf("bb", "cc", "dd", "ee").map { it.repeat(32) }
            for ((peer, tag) in peers.zip(tags)) calls.receive(peer, CallSignal(room, room, tag, "", CallAction.JOIN))
            assertEquals(3, calls.state.value?.participants?.size)
            assertEquals(3, media.offers)
            calls.receive(peers.first(), CallSignal(room, room, tags.first(), "", CallAction.LEAVE))
            calls.receive(peers.first(), CallSignal(room, room, tags.first(), "", CallAction.JOIN))
            assertEquals(2, calls.state.value?.participants?.size)
            calls.hangUp()
            assertTrue(media.closed)
        } finally { Dispatchers.resetMain() }
    }

    private class FakeMedia : CallMedia {
        override val eglContext: EglBase.Context? = null
        override val localVideo: VideoTrack? = null
        var links = 0
        var offers = 0
        var closed = false
        var report: ((RtcLink) -> Unit)? = null
        override fun link(description: (Boolean, String) -> Unit, ice: (CallIce) -> Unit, status: (RtcLink) -> Unit, video: (VideoTrack?) -> Unit): CallLink {
            links++
            report = status
            return object : CallLink {
                override fun offer() { offers++ }
                override fun receiveOffer(sdp: String) = Unit
                override fun receiveAnswer(sdp: String) = Unit
                override fun receiveIce(candidate: CallIce) = Unit
                override fun close() = Unit
            }
        }
        override fun mute(muted: Boolean) = Unit
        override fun speaker(on: Boolean) = Unit
        override fun camera(on: Boolean) = true
        override fun close() { closed = true }
    }
}
