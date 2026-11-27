package com.zdtd.chat.transport

import android.os.SystemClock
import android.util.AtomicFile
import com.zdtd.chat.core.AutoConfig
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection

internal data class YggCandidate(val endpoint: String, val key: String) {
    val dialUri: String get() = "$endpoint?key=$key"
}

internal class YggPeerDirectory(filesDir: File) {
    private val cache = AtomicFile(File(filesDir, "ygg-public-directory.json"))
    private val localSuccess = AtomicFile(File(filesDir, "ygg-last-handshakes.txt"))

    fun preferred(): List<String> = runCatching {
        localSuccess.openRead().bufferedReader().useLines { lines -> lines.take(8).filter { hexKey.matches(it) }.toList() }
    }.getOrDefault(emptyList())

    fun rememberSuccess(keys: List<String>) {
        runCatching {
            val output = localSuccess.startWrite()
            try {
                output.write(keys.take(8).joinToString("\n").toByteArray(Charsets.US_ASCII))
                localSuccess.finishWrite(output)
            } catch (error: IOException) { localSuccess.failWrite(output); throw error }
        }
    }

    fun rank(candidates: List<YggCandidate>, preferred: List<String>): List<YggCandidate> =
        candidates.sortedBy { preferred.indexOf(it.key).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }

    fun cached(): List<YggCandidate> = runCatching {
        val raw = cache.openRead().use { readBody(it) }
        parse(raw.toString(Charsets.UTF_8), System.currentTimeMillis(), CACHE_MAX_AGE_MS)
    }.getOrDefault(emptyList())

    // null: чтение не удалось; пустой результат: каталог прочитан, но пригодных записей нет.
    fun refresh(): List<YggCandidate>? = runCatching {
        val connection = URL(DIRECTORY).openConnection() as HttpsURLConnection
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        val bytes = try {
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "ZDTChat/${AutoConfig.APP_VERSION} (Android)")
            connection.setRequestProperty("Accept-Encoding", "gzip")
            check(connection.responseCode == HttpsURLConnection.HTTP_OK)
            connection.inputStream.use { stream ->
                if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
                    GZIPInputStream(stream).use { readBody(it, deadline) }
                } else readBody(stream, deadline)
            }
        } finally {
            connection.disconnect()
        }
        val peers = parse(bytes.toString(Charsets.UTF_8), System.currentTimeMillis())
        if (peers.isNotEmpty()) runCatching {
            val output = cache.startWrite()
            try {
                output.write(bytes)
                cache.finishWrite(output)
            } catch (error: IOException) {
                cache.failWrite(output)
                throw error
            }
        }
        peers
    }.getOrNull()

    companion object {
        private const val DIRECTORY = "https://publicpeers.neilalexander.dev/publicnodes.json"
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024
        private const val FRESH_WINDOW_SEC = 15 * 60L
        private const val CACHE_MAX_AGE_MS = 24 * 60 * 60_000L
        private val schemes = setOf("tls", "tcp", "wss", "quic")
        private val hexKey = Regex("[0-9a-f]{64}")

        private data class Sighting(val candidate: YggCandidate, val seen: Long, val rtt: Int)

        internal fun parse(raw: String, nowMs: Long, maxAgeMs: Long = 4 * 60 * 60_000L): List<YggCandidate> {
            val root = JSONObject(raw)
            val now = nowMs / 1000L
            var updated = 0L
            val sightings = ArrayList<Sighting>()
            for (group in root.keys()) {
                val peers = root.optJSONObject(group) ?: continue
                for (entry in peers.keys()) {
                    val meta = peers.optJSONObject(entry) ?: continue
                    val stamp = meta.optLong("updated")
                    if (stamp in 1..(now + 300)) updated = maxOf(updated, stamp)
                    if (!meta.optBoolean("up") || meta.optInt("proto_minor", 5) < 5) continue
                    val key = meta.optString("key").trim().lowercase(Locale.ROOT)
                    if (!hexKey.matches(key) || key.all { it == '0' }) continue
                    val endpoint = endpointId(entry) ?: continue
                    val seen = meta.optLong("last_seen")
                    val rtt = meta.optInt("response_ms", -1).takeIf { it >= 0 } ?: Int.MAX_VALUE
                    sightings += Sighting(YggCandidate(endpoint, key), seen, rtt)
                }
            }
            if (updated == 0L || now - updated > maxAgeMs / 1_000L) return emptyList()
            return sightings.asSequence()
                // Относительно времени снимка, а не времени его загрузки на телефоне.
                .filter { it.seen > 0 && it.seen in (updated - FRESH_WINDOW_SEC)..(updated + 300) }
                .sortedWith(compareByDescending<Sighting> { it.seen }.thenBy { it.rtt }.thenBy { it.candidate.endpoint })
                .map { it.candidate }
                .distinctBy { it.endpoint }
                .take(400)
                .toList()
        }

        internal fun endpointId(raw: String): String? {
            if (raw.length > 512) return null
            val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (scheme !in schemes || uri.rawUserInfo != null || uri.rawFragment != null || '%' in host) return null
            val port = if (scheme == "wss" && uri.port == -1) 443 else uri.port
            if (port !in 1..65535) return null
            val path = if (scheme == "wss") uri.rawPath.orEmpty() else ""
            if (scheme != "wss" && uri.rawPath.orEmpty() !in listOf("", "/")) return null
            // Параметры из каталога не передаём ядру. Используем только опубликованный ключ.
            return "$scheme://$host:$port$path"
        }

        private fun readBody(stream: InputStream, deadline: Long = Long.MAX_VALUE): ByteArray {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                if (SystemClock.elapsedRealtime() >= deadline) throw IOException("directory timeout")
                val count = stream.read(buffer)
                if (count < 0) return bytes.toByteArray()
                if (bytes.size() + count > MAX_BODY_BYTES) throw IOException("directory too large")
                bytes.write(buffer, 0, count)
            }
        }
    }
}
