package com.zdtd.chat.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.ProtectedRoom
import com.zdtd.chat.core.RoomAvatar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoomSetupDialog(onDismiss: () -> Unit, onCreate: (String) -> Boolean, onJoin: (String, String) -> Boolean, onScan: () -> Unit) {
    var joining by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Закрытый чат") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!joining, { joining = false; failed = false }, SegmentedButtonDefaults.itemShape(0, 2)) { Text("Создать") }
                    SegmentedButton(joining, { joining = true; failed = false }, SegmentedButtonDefaults.itemShape(1, 2)) { Text("Войти") }
                }
                Text(if (joining) "Вставьте ключ, который передал участник. Это название используется, пока не получено общее название комнаты." else "Название видно участникам. Ключ создаётся автоматически; передавайте его по защищённому каналу.")
                OutlinedTextField(name, { name = it.take(ProtectedRoom.MAX_NAME_CHARS); failed = false },
                    label = { Text(if (joining) "Временное название" else "Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (joining) OutlinedTextField(code, { code = it.take(128); failed = false }, label = { Text("Ключ входа") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                if (joining) OutlinedButton(onClick = onScan) { Text("Сканировать QR комнаты") }
                if (failed) Text(if (joining) "Не удалось войти. Проверьте ключ или доступность хранилища." else "Не удалось сохранить чат. Проверьте название.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = { failed = !(if (joining) onJoin(name, code) else onCreate(name)) },
            enabled = if (joining) code.isNotBlank() else name.isNotBlank()) { Text(if (joining) "Войти" else "Создать") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
internal fun RoomSettingsDialog(
    onDismiss: () -> Unit,
    onShare: () -> Boolean,
    onCopy: () -> Boolean,
    onLeave: () -> Boolean,
    onQr: () -> Unit,
    room: ChatConversation? = null,
    onSaveMetadata: (String?, String?) -> Boolean = { _, _ -> false },
) {
    var confirming by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var name by remember(room?.id) { mutableStateOf<String?>(null) }
    var avatar by remember(room?.id) { mutableStateOf<String?>(null) }
    var loadingAvatar by remember(room?.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            loadingAvatar = true
            feedback = ""
            scope.launch {
                val result = withContext(Dispatchers.IO) { readRoomAvatar(context, uri) }
                loadingAvatar = false
                if (result != null) avatar = result
                else feedback = "Не удалось открыть аватар. Выберите JPEG или PNG до 5 МиБ и 4096 пикселей по стороне."
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (confirming) confirming = false else onDismiss() },
        title = { Text(if (confirming) "Выйти из чата?" else "Настройки закрытого чата") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirming) Text("Ключ будет удалён с этого устройства. Локальная история сохранится, но для повторного входа понадобится ключ.")
                else {
                    Text("Войти может любой, у кого есть ключ. Не публикуйте его открыто.")
                    if (room != null) {
                        Text("Любой участник с ключом может изменить название и аватар для всех. Администратора нет.",
                            style = MaterialTheme.typography.bodySmall)
                        val displayName = name ?: room.displayName
                        val displayAvatar = remember(avatar, room.avatarBase64) { avatar?.let(RoomAvatar::displayBase64) ?: room.avatarBase64 }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Avatar(displayAvatar, displayName)
                            TextButton(onClick = { picker.launch("image/*") }, enabled = !loadingAvatar) {
                                Text(if (loadingAvatar) "Загрузка…" else "Выбрать аватар")
                            }
                        }
                        if (displayAvatar.isNotEmpty()) TextButton(onClick = { avatar = ""; feedback = "" }, enabled = !loadingAvatar) {
                            Text("Удалить аватар")
                        }
                        OutlinedTextField(displayName, { name = it.take(ProtectedRoom.MAX_NAME_CHARS); feedback = "" },
                            label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        val editedName = name?.takeIf { it != room.displayName }
                        FilledTonalButton(onClick = {
                            if (onSaveMetadata(editedName, avatar)) {
                                name = null
                                avatar = null
                                feedback = "Сохранено"
                            } else feedback = "Не удалось сохранить изменения. Проверьте название либо попробуйте ещё раз."
                        }, enabled = !loadingAvatar && (editedName != null || avatar != null) &&
                            (editedName == null || ProtectedRoom.normalizeName(editedName) != null), modifier = Modifier.fillMaxWidth()) {
                            Text("Сохранить изменения")
                        }
                        HorizontalDivider()
                    }
                    FilledTonalButton(onClick = onQr, modifier = Modifier.fillMaxWidth()) { Text("Показать QR комнаты") }
                    FilledTonalButton(onClick = { if (!onShare()) feedback = "Не удалось открыть меню отправки." }, modifier = Modifier.fillMaxWidth()) { Text("Поделиться ключом") }
                    TextButton(onClick = { feedback = if (onCopy()) "Ключ скопирован" else "Не удалось скопировать ключ" }) { Text("Копировать ключ") }
                }
                if (feedback.isNotBlank()) Text(feedback, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = {
            if (!confirming) { confirming = true; feedback = "" }
            else if (!onLeave()) feedback = "Не удалось удалить ключ с устройства."
        }) { Text("Выйти из чата", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { if (confirming) confirming = false else onDismiss() }) { Text(if (confirming) "Отмена" else "Закрыть") } },
    )
}

private const val ROOM_AVATAR_MAX_INPUT = 5 * 1024 * 1024
private const val ROOM_AVATAR_MAX_SIDE = 4_096
private const val ROOM_AVATAR_MAX_PIXELS = 12L * 1024 * 1024
private const val ROOM_AVATAR_DECODE_SIDE = 512

private fun readRoomAvatar(context: Context, uri: Uri): String? = runCatching {
    val data = context.contentResolver.openInputStream(uri)?.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (read == 0 || output.size() + read > ROOM_AVATAR_MAX_INPUT) return@runCatching null
            output.write(buffer, 0, read)
        }
        output.toByteArray()
    } ?: return@runCatching null
    encodeRoomAvatar(data)
}.getOrNull()

/** Read structural and decoder bounds before allocating pixels. Send only a freshly rendered raster. */
internal fun encodeRoomAvatar(data: ByteArray): String? = runCatching {
    if (data.size > ROOM_AVATAR_MAX_INPUT) return@runCatching null
    val image = MediaGuard.inspect(data)?.takeIf { it.mime == "image/jpeg" || it.mime == "image/png" } ?: return@runCatching null
    val side = maxOf(image.width, image.height)
    if (side > ROOM_AVATAR_MAX_SIDE || image.width.toLong() * image.height > ROOM_AVATAR_MAX_PIXELS) return@runCatching null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    if (bounds.outWidth != image.width || bounds.outHeight != image.height || bounds.outMimeType != image.mime) return@runCatching null
    var sample = 1
    while ((side + sample - 1) / sample > ROOM_AVATAR_DECODE_SIDE) sample *= 2
    val source = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }) ?: return@runCatching null
    try {
        if (source.width !in 1..ROOM_AVATAR_DECODE_SIDE || source.height !in 1..ROOM_AVATAR_DECODE_SIDE) return@runCatching null
        val square = minOf(source.width, source.height)
        val crop = Bitmap.createBitmap(source, (source.width - square) / 2, (source.height - square) / 2, square, square)
        try {
            val thumbnail = Bitmap.createScaledBitmap(crop, RoomAvatar.SIDE, RoomAvatar.SIDE, true)
            try {
                val pixels = IntArray(RoomAvatar.SIDE * RoomAvatar.SIDE)
                thumbnail.getPixels(pixels, 0, RoomAvatar.SIDE, 0, 0, RoomAvatar.SIDE, RoomAvatar.SIDE)
                RoomAvatar.pack(pixels)
            } finally { if (thumbnail !== crop) thumbnail.recycle() }
        } finally { if (crop !== source) crop.recycle() }
    } finally { source.recycle() }
}.getOrNull()
