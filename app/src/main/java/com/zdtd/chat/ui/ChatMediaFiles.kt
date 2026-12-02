package com.zdtd.chat.ui

import android.util.LruCache
import androidx.annotation.WorkerThread
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.MediaGuard
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal val chatMediaInspectionDispatcher = Dispatchers.IO.limitedParallelism(2)

private data class MediaFileStamp(val path: String, val length: Long, val modified: Long)
private data class CheckedMediaFile(val type: MediaGuard.Type?)
private data class TrackKey(val file: MediaFileStamp, val kind: AttachmentKind)

private val checkedMediaFiles = LruCache<MediaFileStamp, CheckedMediaFile>(64)
private val approvedTracks = LruCache<TrackKey, Boolean>(32)
private val trackLocks = Array(16) { Mutex() }

private fun File.stamp(): MediaFileStamp? = length().takeIf { it in 12L..MediaGuard.MAX_BYTES.toLong() }
    ?.let { MediaFileStamp(path, it, lastModified()) }

/** Одна структурная проверка для предпросмотра в пузырьке и полноэкранного просмотра без удержания байтов файла. */
@WorkerThread
internal fun inspectLocalMedia(path: String): MediaGuard.Type? = try {
    val file = File(path)
    val stamp = file.stamp()
    if (stamp == null) null else {
        val cached = checkedMediaFiles.get(stamp)
        if (cached != null) cached.type else {
            val checked = MediaGuard.inspectFile(file)
            if (file.stamp() == stamp) {
                checkedMediaFiles.put(stamp, CheckedMediaFile(checked))
                checked
            } else null
        }
    }
} catch (_: Exception) {
    null
}

/** FILE здесь — список разрешённых M4A-голосовых, а не общих вложений. */
internal suspend fun checkChatTracks(path: String, kind: AttachmentKind, check: (File) -> Boolean): Boolean =
    withContext(chatMediaInspectionDispatcher) {
        val file = File(path)
        val lock = trackLocks[path.hashCode() and (trackLocks.size - 1)]
        lock.withLock {
            val stamp = file.stamp() ?: return@withLock false
            val key = TrackKey(stamp, kind)
            approvedTracks.get(key)?.let { return@withLock it }
            val result = try {
                val type = if (kind == AttachmentKind.FILE) MediaGuard.inspectFile(file, m4a = true)
                else inspectLocalMedia(path)
                currentCoroutineContext().ensureActive()
                type?.kind == kind && check(file)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            currentCoroutineContext().ensureActive()
            if (file.stamp() != stamp) return@withLock false
            approvedTracks.put(key, result)
            result
        }
    }
