package com.zdtd.chat.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun AccountWelcome(
    creating: Boolean,
    canRestore: Boolean,
    onCreate: () -> Unit,
    onRestore: () -> Unit,
    status: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val entrance = remember { MutableTransitionState(false).apply { targetState = true } }
    val motion = sheetSurfaceMotion(slideDivisor = 24)
    Box(
        Modifier.fillMaxSize().background(colors.surface).statusBarsPadding().navigationBarsPadding().imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(visibleState = entrance, enter = motion.enter, exit = motion.exit, label = "welcome-surface") {
            Column(Modifier.widthIn(max = 448.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(48.dp).background(colors.primaryContainer, MaterialTheme.shapes.small),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Forum, null, tint = colors.primary, modifier = Modifier.size(28.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("ZDT Чат", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                            color = colors.onSurface, modifier = Modifier.semantics { heading() })
                        Text("Без номера телефона", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Личные переписки и закрытые группы в сети ZDT-D.", style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurface)
                    Button(onClick = onCreate, enabled = !creating, shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("welcome-create")) {
                        Text(if (creating) "Создаём аккаунт…" else "Создать новый аккаунт", modifier = Modifier.weight(1f))
                        if (creating) CircularProgressIndicator(Modifier.size(18.dp), color = colors.onSurfaceVariant, strokeWidth = 2.dp)
                        else Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(18.dp))
                    }
                }
                HorizontalDivider(color = colors.outlineVariant)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Перенос аккаунта", style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
                        modifier = Modifier.semantics { heading() })
                    Text(if (canRestore) "Уже пользовались чатом? Подготовьте фразу восстановления с прежнего устройства."
                        else "Восстановление недоступно на этом устройстве: нет защищённого ввода.",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    OutlinedButton(onClick = onRestore, enabled = canRestore && !creating, shape = MaterialTheme.shapes.small,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.secondary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("welcome-restore")) {
                        Text("Восстановить по 12 словам", modifier = Modifier.weight(1f).padding(end = 8.dp))
                        Icon(Icons.Filled.Devices, null, modifier = Modifier.size(18.dp))
                    }
                }
                status()
            }
        }
    }
}
