package com.zdtd.chat.ui

import android.Manifest
import android.content.Intent
import android.content.ClipData
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.zdtd.chat.core.ContactInvitation
import com.zdtd.chat.core.MediaGuard
import com.zdtd.chat.core.QrRasterDecoder
import com.zdtd.chat.core.ProtectedRoom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContactQrSheet(code: String, onDismiss: () -> Unit, onRefresh: () -> Unit, onAccept: (String) -> Boolean,
    roomMode: Boolean = false, startScanning: Boolean = false, onJoinRoom: ((String, String) -> Boolean)? = null,
    onRepair: ((String) -> Boolean)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var scanning by rememberSaveable { mutableStateOf(startScanning) }
    var roomName by remember { mutableStateOf("") }
    var conflict by remember(input) { mutableStateOf(false) }
    var cameraActive by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    var readingGallery by remember { mutableStateOf(false) }
    val qrBitmap = key(code) {
        produceState<Bitmap?>(null) { value = withContext(Dispatchers.Default) { createContactQr(code) } }.value
    }
    val image = remember(qrBitmap) { qrBitmap?.asImageBitmap() }
    val ownInvite = key(code, roomMode) {
        produceState<ContactInvitation?>(null) {
            if (!roomMode && code.isNotEmpty()) value = withContext(Dispatchers.Default) { ContactInvitation.parse(code, System.currentTimeMillis()) }
        }.value
    }
    val invitation = remember(input) { ContactInvitation.parse(input.trim(), System.currentTimeMillis()) }
    val roomCode = remember(input) { ProtectedRoom.join("", input)?.invite() }
    val useScan: (String) -> Unit = { raw ->
        val scanned = raw.trim()
        when {
            scanned.startsWith(ProtectedRoom.INVITE_PREFIX) && onJoinRoom != null -> {
                if (ProtectedRoom.join("", scanned) == null) error = "QR комнаты повреждён: не совпадает контрольная сумма."
                else { cameraActive = false; input = scanned; error = "" }
            }
            roomMode -> error = "Для входа нужен QR закрытой комнаты, а не личного контакта."
            !scanned.startsWith(ContactInvitation.PREFIX) -> error = "QR прочитан, но это не приглашение ZDT Chat."
            ContactInvitation.parse(scanned, System.currentTimeMillis()) == null -> error = "QR прочитан, но приглашение просрочено или повреждено. Попросите новый код."
            else -> {
                cameraActive = false
                input = scanned
                error = ""
            }
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            readingGallery = true
            error = ""
            val read = withContext(Dispatchers.IO) {
                try { context.contentResolver.openInputStream(uri)?.use(::decodeContactQr) }
                catch (_: Exception) { null }
            }
            readingGallery = false
            if (read == null) error = "Не удалось распознать QR. Выберите исходный снимок, сохраните поля вокруг кода или вставьте приглашение текстом."
            else useScan(read)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && scanning) {
            cameraActive = true
            cameraDenied = false
        }
        if (!granted) {
            cameraDenied = true
            error = "Доступ к камере не предоставлен. Разрешите его в Android, выберите изображение или вставьте код."
        }
    }
    val permissionDetails = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val openCamera: () -> Unit = {
        error = ""
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraDenied = false
            cameraActive = true
        } else permission.launch(Manifest.permission.CAMERA)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (roomMode) "QR закрытого чата" else "QR-контакт", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Закрыть") }
            }
            if (!roomMode || code.isNotBlank()) InviteModeSelector("Мой QR", "Сканировать", secondSelected = scanning) { scan ->
                scanning = scan
                if (!scan) { cameraActive = false; cameraDenied = false }
                error = ""
            }
            if (!scanning) {
                PanelSection(if (roomMode) "Ключ комнаты" else "Одноразовое приглашение") {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(if (roomMode) "Этот QR содержит ключ комнаты. Передавайте его только участникам: по нему можно войти и читать чат."
                            else "Код действует 10 минут. Для личного чата достаточно одного сканирования на пару телефонов.",
                            style = MaterialTheme.typography.bodyMedium)
                        if (image != null) Image(image, if (roomMode) "QR для входа в комнату" else "Одноразовый QR-контакт",
                            Modifier.align(Alignment.CenterHorizontally).widthIn(max = 268.dp).fillMaxWidth().aspectRatio(1f),
                            filterQuality = FilterQuality.None)
                        else Text("QR пока недоступен", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ownInvite?.let { invite ->
                            Text(if (invite.overlayNode != null) "Маршрут Yggdrasil включён: знакомство возможно без брокера."
                                else "Код без маршрута Yggdrasil. Если брокер недоступен, обновите код после запуска оверлея.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    PanelDivider()
                    PanelAction("Поделиться", Icons.Filled.Share, enabled = image != null) {
                        if (qrBitmap != null) scope.launch {
                            val uri = withContext(Dispatchers.IO) { shareableContactQr(context, qrBitmap) }
                            runCatching {
                                checkNotNull(uri)
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    clipData = ClipData.newUri(context.contentResolver, "Личный QR-контакт", uri)
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_TEXT, code)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }, "Поделиться приглашением"))
                            }.onFailure { error = "Не удалось отправить QR." }
                        }
                    }
                    if (!roomMode) {
                        PanelDivider()
                        PanelAction("Новый код", Icons.Filled.Refresh, onClick = onRefresh)
                    }
                }
            } else {
                PanelSection("Считать QR") {
                    if (cameraActive) QrCameraWindow(onQr = useScan, onCameraError = {
                        cameraActive = false
                        error = "Камера недоступна. Выберите изображение или вставьте код."
                    })
                    PanelAction(if (cameraActive) "Выключить камеру" else "Камера", Icons.Filled.CameraAlt, enabled = !readingGallery) {
                        if (cameraActive) cameraActive = false else openCamera()
                    }
                    PanelDivider()
                    PanelAction("Из галереи", Icons.Filled.Image, enabled = !readingGallery) { cameraActive = false; gallery.launch("image/*") }
                    if (cameraDenied) {
                        PanelDivider()
                        PanelAction("Разрешить камеру в Android", Icons.AutoMirrored.Filled.OpenInNew) {
                            runCatching {
                                permissionDetails.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)))
                            }.onFailure { error = "Не удалось открыть настройки разрешений." }
                        }
                    }
                    if (readingGallery) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                PanelSection(if (input.isBlank()) "Или вставьте код" else "Приглашение") {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(value = input, onValueChange = { input = it.take(2200); error = "" }, singleLine = true,
                            label = { Text("Код приглашения") }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small)
                        if (roomCode != null && onJoinRoom != null) {
                            OutlinedTextField(roomName, { roomName = it.take(48) }, label = { Text("Название на этом устройстве") },
                                singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small)
                            Button(onClick = { if (!onJoinRoom(roomName, roomCode)) error = "Не удалось сохранить комнату." },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Войти в закрытый чат") }
                        } else if (!roomMode && invitation != null) {
                            val name = invitation.name.ifBlank { "Участник ZDT-D" }
                            Text("Контакт: $name · ${invitation.owner.take(12)}…", style = MaterialTheme.typography.titleSmall)
                            Button(onClick = {
                                if (!onAccept(input)) {
                                    conflict = true
                                    error = "Не удалось добавить контакт. Если это ваш собеседник и старые ключи не совпадают, можно заново связать диалог."
                                }
                            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Подключить личный чат") }
                            if (conflict && onRepair != null) OutlinedButton(onClick = {
                                if (!onRepair(input)) error = "Восстановление не выполнено. Проверьте, что код свежий и не ваш собственный."
                            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Заменить мой ключ ключом из этого QR") }
                        } else if (input.isNotBlank() && error.isBlank()) InviteFeedback("Код недействителен или просрочен.", error = true)
                    }
                }
            }
            if (error.isNotEmpty()) InviteFeedback(error, error = true)
        }
    }
}

private fun shareableContactQr(context: android.content.Context, bitmap: Bitmap): Uri? = runCatching {
    val directory = File(context.cacheDir, "qr-camera").apply { mkdirs() }
    directory.listFiles()?.filter { it.name.startsWith("invite-") && System.currentTimeMillis() - it.lastModified() > 10 * 60_000L }
        ?.forEach { it.delete() }
    val file = File.createTempFile("invite-", ".png", directory)
    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}.getOrNull()

private fun createContactQr(code: String): Bitmap? = runCatching {
    if (code.isBlank()) return null
    val matrix = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 480, 480)
    val pixels = IntArray(matrix.width * matrix.height) { if (matrix[it % matrix.width, it / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}.getOrNull()

private fun decodeContactQr(stream: java.io.InputStream): String? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16_384)
    while (true) {
        val n = stream.read(buffer)
        if (n < 0) break
        if (output.size() + n > MediaGuard.MAX_BYTES) return null
        output.write(buffer, 0, n)
    }
    val bytes = output.toByteArray()
    if (MediaGuard.qrRasterMime(bytes) == null) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width !in 1..MediaGuard.MAX_SIDE || height !in 1..MediaGuard.MAX_SIDE || width.toLong() * height > MediaGuard.MAX_PIXELS) return null
    var sample = 1
    while (maxOf(width, height) / sample > 3_072 || (width / sample).toLong() * (height / sample) > 6_000_000L) sample *= 2
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample; inScaled = false }) ?: return null
    try {
        val luma = ByteArray(bitmap.width * bitmap.height)
        val line = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(line, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (x in line.indices) {
                val pixel = line[x]
                val gray = ((pixel ushr 16 and 255) + 2 * (pixel ushr 8 and 255) + (pixel and 255)) / 4
                val alpha = pixel ushr 24
                luma[y * bitmap.width + x] = ((gray * alpha + 255 * (255 - alpha)) / 255).toByte()
            }
        }
        return QrRasterDecoder.decode(luma, bitmap.width, bitmap.height, fromGallery = true)
    } finally { bitmap.recycle() }
}
