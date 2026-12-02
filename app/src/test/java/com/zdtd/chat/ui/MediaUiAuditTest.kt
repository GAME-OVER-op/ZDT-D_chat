package com.zdtd.chat.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaUiAuditTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun voiceWaveformIsStableBoundedAndEmptyForMissingFile() {
        val file = temp.newFile()
        file.writeBytes(ByteArray(256) { (it * 7).toByte() })
        val first = voiceWaveform(file.path, bars = 16)
        assertEquals(16, first.size)
        assertTrue(first.all { it in 0.18f..1f })
        assertEquals(first, voiceWaveform(file.path, bars = 16))
        assertTrue(voiceWaveform(File(temp.root, "missing.m4a").path, bars = 16).all { it == 0.18f })
        assertTrue(voiceWaveform(file.path, bars = 0).isEmpty())
    }

    @Test
    fun voiceDraftReportsErrorsWithoutRecordingAndResetsCleanly() {
        val draft = VoiceDraft(RuntimeEnvironment.getApplication())
        assertFalse(draft.active)
        assertFalse(draft.canStop)
        assertEquals("Запись голоса…", draft.label)
        var sent = 0
        draft.send { sent++; true }
        assertEquals(0, sent)
        draft.denied()
        assertEquals("Для голосового сообщения нужен доступ к микрофону.", draft.error)
        draft.clearError()
        assertNull(draft.error)
        draft.discard()
        assertEquals(0L, draft.elapsedMs)
    }

    @Test
    fun voiceTimePadsSecondsAndKeepsLongDurationsReadable() {
        assertEquals("0:00", chatAudioTime(0L))
        assertEquals("2:05", chatAudioTime(125_000L))
        assertEquals("120:00", chatAudioTime(120 * 60_000L))
    }
}
