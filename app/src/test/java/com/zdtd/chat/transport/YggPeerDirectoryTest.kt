package com.zdtd.chat.transport

import com.example.engine.YggNativeCoreBridge
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class YggPeerDirectoryTest {
    @get:Rule val files = TemporaryFolder()

    private val now = 1_794_000_000_000L
    private val stamp = now / 1000L - 2_400L
    private val key = "ab".repeat(32)

    @Test
    fun ranksUsableEntriesAgainstThePublisherStampAndIgnoresDirectoryOptions() {
        val peers = YggPeerDirectory.parse(document(stamp), now)

        assertEquals(listOf("wss://fast.example:443/Mesh", "tls://slow.example:444"), peers.map { it.endpoint })
        assertEquals("wss://fast.example:443/Mesh?key=$key", peers.first().dialUri)
    }

    @Test
    fun rejectsStaleSnapshotsAndUsesRecentDiskSnapshot() {
        assertTrue(YggPeerDirectory.parse(document(stamp - 24 * 3600), now).isEmpty())
        val dir = files.newFolder()
        val directory = YggPeerDirectory(dir)
        val snapshot = dir.resolve("ygg-public-directory.json")
        assertTrue(directory.cached().isEmpty())

        val clock = System.currentTimeMillis() / 1_000L
        snapshot.writeText(document(clock - 5 * 3600))
        assertEquals(2, directory.cached().size)

        snapshot.writeText(document(clock - 25 * 3600))
        assertTrue(directory.cached().isEmpty())
        snapshot.writeText("{invalid")
        assertTrue(directory.cached().isEmpty())
        Files.newByteChannel(snapshot.toPath(), java.nio.file.StandardOpenOption.WRITE).use { channel ->
            channel.position(2 * 1024 * 1024L)
            channel.write(java.nio.ByteBuffer.wrap(byteArrayOf(1)))
        }
        assertTrue(directory.cached().isEmpty())
    }

    @Test
    fun onlyOverlayHandshakeCountsAsAConfirmedEndpoint() {
        val live = YggNativeCoreBridge.readCoreConfirmedPeers("""{"peers":[
            {"URI":"wss://fast.example:443/Mesh?maxbackoff=10s","Up":true,"Key":"known","Latency":4000000},
            {"URI":"tls://socket-only.example:443","Up":true,"Key":null},
            {"URI":"tls://down.example:443","Up":false,"Key":"known"}
        ]}""")
        assertEquals(mapOf("wss://fast.example:443/Mesh" to 4), live)
    }

    private fun document(updated: Long) = """{"group.md":{
        "wss://FAST.example/Mesh?priority=255": ${entry(updated, rtt = 10)},
        "tls://slow.example:444": ${entry(updated, rtt = 200)},
        "tls://slow.example:444?maxbackoff=3h": ${entry(updated, rtt = 205)},
        "tls://down.example:443": ${entry(updated, up = false)},
        "tcp://deprecated.example:123": ${entry(updated, proto = 4)},
        "quic://stale.example:443": ${entry(updated, age = 901)},
        "tls://noport.example": ${entry(updated)},
        "tls://bad-key.example:443": ${entry(updated, peerKey = "invalid")},
        "https://unsupported.example:443": ${entry(updated)},
        "tls://name@credentials.example:443": ${entry(updated)}
    }}"""

    private fun entry(updated: Long, rtt: Int = 10, up: Boolean = true, proto: Int = 5, age: Long = 20, peerKey: String = key) =
        """{"up":$up,"key":"$peerKey","updated":$updated,"last_seen":${updated - age},"proto_minor":$proto,"response_ms":$rtt}"""
}
