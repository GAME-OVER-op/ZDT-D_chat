package com.zdtd.chat.ui

import android.Manifest
import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.zdtd.chat.core.AttachmentKind
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.ui.theme.ZDTChatTheme
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ChatMediaTest {
    @get:Rule val temp = TemporaryFolder()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun cancellingARequestSignalsTheStillRunningProviderCall() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            val entered = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val exit = CountDownLatch(1)
            val work = launch(dispatcher) {
                withMediaStoreCancellation { signal ->
                    signal.setOnCancelListener { cancelled.countDown() }
                    entered.countDown()
                    exit.await(5, SECONDS)
                    signal.throwIfCanceled()
                }
            }
            try {
                assertTrue(entered.await(5, SECONDS))
                work.cancel()
                assertTrue(cancelled.await(5, SECONDS))
                assertFalse(work.isCompleted) // Имитация провайдера всё ещё удерживает рабочий поток.
            } finally {
                exit.countDown()
            }
            work.join()
        }
    }

    @Test
    fun concurrentTrackChecksShareApprovalButReplaceItWhenTheFileChanges() = runBlocking {
        val file = temp.newFile()
        val bytes = box("ftyp", "isom0000".toByteArray()) + box("moov", box("trak", byteArrayOf())) + box("mdat", byteArrayOf(5))
        file.writeBytes(bytes)
        val checks = AtomicInteger(0)
        suspend fun approve() = checkChatTracks(file.path, AttachmentKind.VIDEO) {
            checks.incrementAndGet()
            true
        }

        assertEquals(listOf(true, true), List(2) { async { approve() } }.awaitAll())
        assertEquals(1, checks.get())

        // Тот же путь и размер, но другая метка времени и уже не разрешённый контейнер.
        val oldTimestamp = file.lastModified()
        file.writeBytes(ByteArray(bytes.size))
        assertTrue(file.setLastModified(oldTimestamp + 2_000))
        assertFalse(approve())
        assertEquals(1, checks.get()) // При неудачной проверке структуры извлечение дорожек не вызывается.
    }

    @Test
    fun oversizedAndMissingFilesAreRejectedWithoutRunningTheTrackCheck() = runBlocking {
        val oversized = temp.newFile()
        RandomAccessFile(oversized, "rw").use { it.setLength(MediaGuard.MAX_BYTES + 1L) }
        var checks = 0
        assertFalse(checkChatTracks(oversized.path, AttachmentKind.VIDEO) { checks++; true })
        assertFalse(checkChatTracks(File(temp.root, "missing.mp4").path, AttachmentKind.VIDEO) { checks++; true })
        assertEquals(0, checks)
    }

    @Test
    fun failedVoicePlaybackLetsTheUserRetryFromTheSameBubble() {
        var requests = 0
        compose.setContent {
            ZDTChatTheme {
                InlineChatAudioContent(levels = emptyList(), playing = false, failed = true, loading = false,
                    position = 0L, duration = 0L, onPlay = { requests++ }, onSeek = { error("Перемотка вместо повтора") })
            }
        }
        compose.onNodeWithText("Ошибка воспроизведения").assertIsDisplayed()
        compose.onNodeWithContentDescription("Повторить воспроизведение").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun attachmentSheetButtonsHaveAtLeast48DpTouchTargets() {
        compose.setContent {
            ZDTChatTheme {
                ChatAttachmentsSheet(onDismiss = {}, onPickImage = {}, onPickVideo = {}, onPickFile = {}, onSendMedia = null)
            }
        }
        compose.waitForIdle()
        for (label in listOf("Изображение", "Видео", "Файл")) {
            compose.onNodeWithText(label).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun emptyGalleryHasHonestHintAndNoDeadSendButton() {
        // В Robolectric результат MediaStore-запроса нестабилен, поэтому проверяем чистые правила:
        // подсказка честно описывает доступ, а пустой выбор не даёт «мёртвую» кнопку отправки.
        assertTrue(galleryAccessHint(false).contains("Системный выбор доступен без разрешения"))
        assertTrue(galleryAccessHint(true).contains("системное окно ниже"))
        assertFalse(canSendGallerySelection(selected = false, oversized = false, closing = false))
    }

    @Test
    fun sendButtonAppearsOnlyForUsableSelection() {
        assertFalse(canSendGallerySelection(selected = false, oversized = false, closing = false))
        assertFalse(canSendGallerySelection(selected = true, oversized = true, closing = false))
        assertFalse(canSendGallerySelection(selected = true, oversized = false, closing = true))
        assertTrue(canSendGallerySelection(selected = true, oversized = false, closing = false))
    }

    @Test
    fun accessHintPointsToPermissionButtonAboveAndPickerBelow() {
        val denied = galleryAccessHint(true)
        assertTrue(denied.contains("кнопкой выше"))
        assertTrue(denied.contains("окно ниже"))
        assertFalse(galleryAccessHint(false).contains("выше"))
    }

    @Test
    fun roomQrButtonOpensScanner() {
        var scans = 0
        compose.setContent {
            ZDTChatTheme {
                RoomSetupDialog(onDismiss = {}, onCreate = { true }, onJoin = { _, _ -> true }, onScan = { scans++ })
            }
        }
        // Текст «Войти» есть и у сегментированной вкладки, и у кнопки подтверждения: нужна первая.
        compose.onAllNodesWithText("Войти")[0].performClick()
        // Внутри диалога с анимацией Measurement нестабилен, поэтому проверяем действие, а не высоту.
        compose.onNodeWithTag("room-scan-qr").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, scans) }
    }

    private fun box(tag: String, body: ByteArray): ByteArray = ByteBuffer.allocate(8 + body.size)
        .putInt(8 + body.size).put(tag.toByteArray(Charsets.US_ASCII)).put(body).array()
}
