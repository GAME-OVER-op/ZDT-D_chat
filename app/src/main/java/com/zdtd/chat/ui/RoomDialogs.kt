package com.zdtd.chat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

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
                Text(if (joining) "Вставьте ключ, который передал участник. Имя чата видно только вам." else "Ключ создаётся автоматически. Поделитесь им с участниками по защищённому каналу.")
                OutlinedTextField(name, { name = it.take(48) }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (joining) OutlinedTextField(code, { code = it.take(128); failed = false }, label = { Text("Ключ входа") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                if (joining) OutlinedButton(onClick = onScan) { Text("Сканировать QR комнаты") }
                if (failed) Text(if (joining) "Не удалось войти. Проверьте ключ или доступность хранилища." else "Не удалось сохранить чат.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = { failed = !(if (joining) onJoin(name, code) else onCreate(name)) },
            enabled = if (joining) code.isNotBlank() else name.isNotBlank()) { Text(if (joining) "Войти" else "Создать") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
internal fun RoomSettingsDialog(onDismiss: () -> Unit, onShare: () -> Boolean, onCopy: () -> Boolean, onLeave: () -> Boolean, onQr: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (confirming) confirming = false else onDismiss() },
        title = { Text(if (confirming) "Выйти из чата?" else "Настройки закрытого чата") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirming) Text("Ключ будет удалён с этого устройства. Локальная история сохранится, но для повторного входа понадобится ключ.")
                else {
                    Text("Войти может любой, у кого есть ключ. Не публикуйте его открыто.")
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
