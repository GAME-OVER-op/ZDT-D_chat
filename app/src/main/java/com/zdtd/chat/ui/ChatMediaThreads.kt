package com.zdtd.chat.ui

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper

private fun mediaHandler(name: String): Handler {
    val thread = HandlerThread(name).apply { start() }
    return Handler(thread.looper)
}

// Один ленивый поток на тип медиа, а не новый поток на чат при переходах.
internal val chatAudioWorker by lazy { mediaHandler("ChatAudio") }
internal val chatRecorderWorker by lazy { mediaHandler("ChatRecorder") }
internal val chatMediaMainHandler by lazy { Handler(Looper.getMainLooper()) }
