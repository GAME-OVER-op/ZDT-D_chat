package com.zdtd.chat.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zdtd.chat.core.ChatConversation
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.ProtectedRoom
import com.zdtd.chat.core.RoomAvatar
import com.zdtd.chat.ui.theme.ZdtPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Два режима приглашений. При крупном шрифте каждому отдаётся вся ширина. */
@Composable
internal fun InviteModeSelector(first: String, second: String, secondSelected: Boolean, onSelect: (Boolean) -> Unit) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainer) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp)) {
            if (maxWidth < 224.dp * LocalDensity.current.fontScale) {
                Column(Modifier.fillMaxWidth().selectableGroup()) {
                    InviteModeOption(first, !secondSelected, Modifier.fillMaxWidth()) { onSelect(false) }
                    InviteModeOption(second, secondSelected, Modifier.fillMaxWidth()) { onSelect(true) }
                }
            } else {
                Row(Modifier.fillMaxWidth().selectableGroup()) {
                    InviteModeOption(first, !secondSelected, Modifier.weight(1f)) { onSelect(false) }
                    InviteModeOption(second, secondSelected, Modifier.weight(1f)) { onSelect(true) }
                }
            }
        }
    }
}

@Composable
private fun InviteModeOption(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.clip(MaterialTheme.shapes.small).selectable(selected, role = Role.Tab, onClick = onClick),
        shape = MaterialTheme.shapes.small, color = if (selected) colors.secondaryContainer else colors.surfaceContainer,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant) {
        Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun InviteFeedback(text: String, error: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.small, color = if (error) colors.errorContainer else colors.surfaceContainer,
        contentColor = if (error) colors.onErrorContainer else ZdtPalette.Green) {
        Text(text, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun RoomSetupDialog(onDismiss: () -> Unit, onCreate: (String) -> Boolean, onJoin: (String, String) -> Boolean, onScan: () -> Unit) {
    var joining by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text("Закрытый чат") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                InviteModeSelector("Создать", "Войти", secondSelected = joining) { joining = it; failed = false }
                if (joining) {
                    FilledTonalButton(onClick = onScan, shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("room-scan-qr")) { Text("Сканировать QR комнаты") }
                    PanelHeading("Или введите ключ")
                    OutlinedTextField(code, { code = it.take(128); failed = false }, label = { Text("Ключ входа") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true,
                        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small)
                }
                OutlinedTextField(name, { name = it.take(ProtectedRoom.MAX_NAME_CHARS); failed = false },
                    label = { Text(if (joining) "Временное название" else "Название") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small)
                Text(if (joining) "Ключ передаёт участник чата. Временное название используется, пока не получено общее."
                    else "Название увидят участники. Ключ будет создан автоматически. Передавайте его только по защищённому каналу.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (failed) InviteFeedback(if (joining) "Не удалось войти. Проверьте ключ или доступность хранилища."
                    else "Не удалось сохранить чат. Проверьте название.", error = true)
            }
        },
        confirmButton = { Button(onClick = { failed = !(if (joining) onJoin(name, code) else onCreate(name)) }, shape = MaterialTheme.shapes.small,
            enabled = if (joining) code.isNotBlank() else name.isNotBlank()) { Text(if (joining) "Войти" else "Создать") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

private enum class RoomSection { INVITE, PROFILE, LEAVE }
private data class RoomNotice(val section: RoomSection, val text: String, val error: Boolean = true)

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
    var notice by remember { mutableStateOf<RoomNotice?>(null) }
    var name by remember(room?.id) { mutableStateOf<String?>(null) }
    var avatar by remember(room?.id) { mutableStateOf<String?>(null) }
    var loadingAvatar by remember(room?.id) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            loadingAvatar = true
            notice = null
            scope.launch {
                val result = withContext(Dispatchers.IO) { readRoomAvatar(context, uri) }
                loadingAvatar = false
                if (result != null) avatar = result
                else {
                    notice = RoomNotice(RoomSection.PROFILE, "Не удалось открыть аватар. Выберите JPEG или PNG до 5 МиБ и 4096 пикселей по стороне.")
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (confirming) confirming = false else onDismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text(if (confirming) "Выйти из чата?" else "Настройки закрытого чата", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (confirming) {
                    Text("Ключ будет удалён с этого устройства. Локальная история сохранится, но для повторного входа понадобится ключ.")
                    notice?.takeIf { it.section == RoomSection.LEAVE }?.let { InviteFeedback(it.text, it.error) }
                } else {
                    PanelSection("Приглашение") {
                        Text("Войти может любой, у кого есть ключ. Не публикуйте его открыто.",
                            Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PanelDivider()
                        PanelAction("Показать QR комнаты", Icons.Filled.QrCode, onClick = onQr)
                        PanelDivider()
                        PanelAction("Поделиться ключом", Icons.Filled.Share) {
                            if (!onShare()) {
                                notice = RoomNotice(RoomSection.INVITE, "Не удалось открыть меню отправки.")
                            }
                        }
                        PanelDivider()
                        PanelAction("Копировать ключ", Icons.Filled.ContentCopy) {
                            val copied = onCopy()
                            notice = RoomNotice(RoomSection.INVITE, if (copied) "Ключ скопирован" else "Не удалось скопировать ключ", error = !copied)
                        }
                        notice?.takeIf { it.section == RoomSection.INVITE }?.let { InviteFeedback(it.text, it.error) }
                    }
                    if (room != null) PanelSection("Название и аватар") {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val displayName = name ?: room.displayName
                            val displayAvatar = remember(avatar, room.avatarBase64) { avatar?.let(RoomAvatar::displayBase64) ?: room.avatarBase64 }
                            Text("Любой участник с ключом может изменить название и аватар для всех. Администратора нет.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Avatar(displayAvatar, displayName, size = 40.dp, decorative = true)
                                TextButton(onClick = { picker.launch("image/*") }, enabled = !loadingAvatar,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                    Text(if (loadingAvatar) "Загрузка…" else "Выбрать аватар")
                                }
                            }
                            if (displayAvatar.isNotEmpty()) TextButton(onClick = { avatar = ""; notice = null },
                                enabled = !loadingAvatar, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Удалить аватар")
                            }
                            OutlinedTextField(displayName, { name = it.take(ProtectedRoom.MAX_NAME_CHARS); notice = null },
                                label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small)
                            val editedName = name?.takeIf { it != room.displayName }
                            FilledTonalButton(onClick = {
                                if (onSaveMetadata(editedName, avatar)) {
                                    name = null
                                    avatar = null
                                    notice = RoomNotice(RoomSection.PROFILE, "Сохранено", error = false)
                                } else {
                                    notice = RoomNotice(RoomSection.PROFILE, "Не удалось сохранить изменения. Проверьте название либо попробуйте ещё раз.")
                                }
                            }, enabled = !loadingAvatar && (editedName != null || avatar != null) &&
                                (editedName == null || ProtectedRoom.normalizeName(editedName) != null),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) {
                                Text("Сохранить изменения")
                            }
                            notice?.takeIf { it.section == RoomSection.PROFILE }?.let { InviteFeedback(it.text, it.error) }
                        }
                    }
                    TextButton(onClick = { confirming = true; notice = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Выйти из чата", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            if (confirming) TextButton(onClick = {
                if (!onLeave()) notice = RoomNotice(RoomSection.LEAVE, "Не удалось удалить ключ с устройства.")
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Выйти из чата", color = MaterialTheme.colorScheme.error) }
            else TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Закрыть") }
        },
        dismissButton = {
            if (confirming) TextButton(onClick = { confirming = false }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Отмена")
            }
        },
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

/** Проверяем структуру и границы декодера до выделения пикселей. Отправляем только заново отрисованный растр. */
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
