package com.zdtd.chat.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zdtd.chat.ChatUiState
import com.zdtd.chat.core.AutoConfig
import com.zdtd.chat.core.ChatMessage
import com.zdtd.chat.ui.theme.MonoStyle
import com.zdtd.chat.ui.theme.ZdtPalette
import com.zdtd.chat.ui.theme.color
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay

private val DAY_LABELS = arrayOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

private fun formatUptime(ms: Long): String {
    val totalMinutes = (ms.coerceAtLeast(0L) / 60_000L)
    val days = totalMinutes / 1440
    val hours = (totalMinutes % 1440) / 60
    val minutes = totalMinutes % 60
    return when {
        days > 0 -> "${days} д ${hours} ч"
        hours > 0 -> "${hours} ч ${minutes} мин"
        else -> "${minutes} мин"
    }
}

private fun dayLabel(date: LocalDate): String = DAY_LABELS[date.dayOfWeek.value - 1]

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onBackground,
        fontWeight = FontWeight.SemiBold,
    )
}

/** Карточка Material 3 с иконкой и заголовком. */
@Composable
private fun MetricCard(
    title: String,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val animatedAccent by rememberAnimatedColor(
        targetValue = accent,
        animationSpec = spring(stiffness = 320f, dampingRatio = 0.78f),
    )
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = ZdtPalette.Surface,
            contentColor = ZdtPalette.TextPrimary,
        ),
        border = BorderStroke(1.dp, ZdtPalette.Border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(34.dp)
                        .background(animatedAccent.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = animatedAccent, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.size(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = ZdtPalette.TextPrimary,
                )
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun StatRow(label: String, value: String, valueColor: Color = ZdtPalette.TextPrimary) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.size(8.dp))
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                fadeIn(animationSpec = spring(stiffness = 320f)) togetherWith
                    fadeOut(animationSpec = spring(stiffness = 320f))
            },
            label = "stat-$label",
        ) { shown ->
            Text(
                text = shown,
                color = valueColor,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Статистика: сегментированный период, анимированные счётчики и прогресс-индикаторы. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(state: ChatUiState, modifier: Modifier = Modifier) {
    var period by rememberSaveable { mutableIntStateOf(7) }
    val periods = listOf(7, 14, 30)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            periods.forEachIndexed { index, days ->
                SegmentedButton(
                    selected = period == days,
                    onClick = { period = days },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = periods.size),
                    label = { Text("$days дн") },
                )
            }
        }

        MetricCard("Сообщество", Icons.Filled.Group, ZdtPalette.BrandBlue) {
            StatRow("Пиры онлайн", state.onlineCount.toString(), ZdtPalette.Green)
            Spacer(Modifier.height(6.dp))
            StatRow("Известно пиров", state.peerCount.toString())
            Spacer(Modifier.height(6.dp))
            StatRow("Сообщений в истории", state.messages.size.toString())
            Spacer(Modifier.height(12.dp))
            val peerFraction = if (state.peerCount == 0) 0f else {
                (state.onlineCount.toFloat() / state.peerCount.toFloat()).coerceIn(0f, 1f)
            }
            LinearProgressIndicator(
                progress = { peerFraction },
                modifier = Modifier.fillMaxWidth().height(5.dp),
                color = ZdtPalette.Green,
                trackColor = ZdtPalette.Border,
            )
        }

        MetricCard("Обмен сообщениями", Icons.Filled.BarChart, ZdtPalette.BrandRed) {
            StatRow("Отправлено", state.sentCount.toString(), ZdtPalette.BrandRed)
            Spacer(Modifier.height(6.dp))
            StatRow("Принято", state.receivedCount.toString(), ZdtPalette.Green)
            Spacer(Modifier.height(12.dp))
            val total = state.sentCount + state.receivedCount
            val sentFraction = if (total == 0L) 0f else state.sentCount.toFloat() / total.toFloat()
            LinearProgressIndicator(
                progress = { sentFraction },
                modifier = Modifier.fillMaxWidth().height(5.dp),
                color = ZdtPalette.BrandRed,
                trackColor = ZdtPalette.BrandBlue.copy(alpha = 0.4f),
            )
        }

        MetricCard("Время работы", Icons.Filled.Info, ZdtPalette.BrandYellow) {
            AnimatedContent(
                targetState = formatUptime(state.uptimeMs),
                transitionSpec = {
                    fadeIn(animationSpec = spring(stiffness = 300f)) togetherWith
                        fadeOut(animationSpec = spring(stiffness = 300f))
                },
                label = "uptime",
            ) { uptime ->
                Text(
                    text = uptime,
                    color = ZdtPalette.TextPrimary,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        MetricCard("Подключение", Icons.Filled.Check, ZdtPalette.Green) {
            AssistChip(
                onClick = {},
                label = { Text(state.connectionLabel) },
                leadingIcon = { OnlineDot() },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = ZdtPalette.Green.copy(alpha = 0.12f),
                    labelColor = ZdtPalette.Green,
                    leadingIconContentColor = ZdtPalette.Green,
                ),
            )
            Spacer(Modifier.height(10.dp))
            Text(state.statusText, color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.bodyMedium)
        }

        MetricCard("Сообщения за $period дней", Icons.Filled.BarChart, ZdtPalette.BrandBlue) {
            MessageHistogram(state, period, Modifier.fillMaxWidth())
        }

        MetricCard("Транспорты", Icons.Filled.Group, ZdtPalette.Teal) {
            val active = state.transports.count { it.available }
            val fraction = if (state.transports.isEmpty()) 0f else {
                active.toFloat() / state.transports.size.toFloat()
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(5.dp),
                color = ZdtPalette.Teal,
                trackColor = ZdtPalette.Border,
            )
            Spacer(Modifier.height(12.dp))
            if (state.transports.isEmpty()) {
                Text(
                    "Транспорты ещё не подключены.",
                    color = ZdtPalette.TextMuted,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.transports.forEach { transport ->
                        val overlay = transport.name == "YGG"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (transport.available) Icons.Filled.Check else Icons.Filled.Close,
                                contentDescription = null,
                                tint = if (transport.available) ZdtPalette.Green else ZdtPalette.TextMuted,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (overlay) "Yggdrasil" else transport.name,
                                    color = ZdtPalette.TextPrimary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(transport.detail, color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.labelSmall)
                                if (!overlay && transport.peers > 0) {
                                    Text("Пиров: ${transport.peers}", color = ZdtPalette.TextMuted, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            AssistChip(
                                onClick = {},
                                label = {
                                    Text(
                                        if (transport.available) "АКТИВЕН" else "НЕДОСТУПЕН",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = if (transport.available) {
                                        ZdtPalette.Green.copy(alpha = 0.12f)
                                    } else {
                                        ZdtPalette.TextMuted.copy(alpha = 0.1f)
                                    },
                                    labelColor = if (transport.available) ZdtPalette.Green else ZdtPalette.TextMuted,
                                ),
                            )
                        }
                    }
                }
                if (state.transports.any { it.name == "YGG" }) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Узлы Yggdrasil помогают построить маршрут и не считаются участниками сообщества.",
                        color = ZdtPalette.TextMuted, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageHistogram(state: ChatUiState, period: Int, modifier: Modifier) {
    val today = LocalDate.now()
    val days = (period - 1 downTo 0).map { today.minusDays(it.toLong()) }
    val counts = state.messages
        .mapNotNull { message ->
            runCatching {
                Instant.ofEpochMilli(message.timestampMs)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()
            }.getOrNull()
        }
        .groupingBy { it }
        .eachCount()
    val maxCount = counts.values.maxOrNull() ?: 0

    Row(modifier = modifier.height(126.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        days.forEach { day ->
            val count = counts[day] ?: 0
            val fraction = if (maxCount == 0) 0f else count.toFloat() / maxCount.toFloat()
            val barHeight by animateDpAsState(
                targetValue = (maxOf(4f, 76f * fraction)).dp,
                animationSpec = spring(stiffness = 260f, dampingRatio = 0.82f),
                label = "bar-$day",
            )
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(76.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .width(if (period > 7) 8.dp else 18.dp)
                            .height(barHeight)
                            .background(
                                if (count == 0) ZdtPalette.Border else ZdtPalette.BrandRed,
                                RoundedCornerShape(6.dp, 6.dp, 0.dp, 0.dp),
                            ),
                    )
                }
                Spacer(Modifier.height(4.dp))
                AnimatedContent(
                    targetState = count.toString(),
                    transitionSpec = {
                        fadeIn(animationSpec = spring(stiffness = 320f)) togetherWith
                            fadeOut(animationSpec = spring(stiffness = 320f))
                    },
                    label = "bar-count-$day",
                ) { shown ->
                    Text(shown, color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.labelSmall)
                }
                Spacer(Modifier.height(2.dp))
                Text(dayLabel(day), color = ZdtPalette.TextMuted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** Инструменты: identity, очистка истории, авто-конфигурация (только чтение), отключение. */
@Suppress("DEPRECATION")
@Composable
fun ToolsScreen(
    state: ChatUiState,
    onClear: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var copied by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MetricCard("Моя личность", Icons.Filled.Lock, ZdtPalette.BrandRed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    base64 = state.me.avatarBase64,
                    name = state.me.displayName.ifEmpty { state.self.cryptoId },
                    accent = ZdtPalette.BrandRed,
                    size = 48.dp,
                    online = true,
                )
                Spacer(Modifier.size(12.dp))
                Column {
                    RoleChip(label = state.self.role.label, accent = state.self.role.color())
                    if (state.self.isSelf) {
                        Spacer(Modifier.size(4.dp))
                        Text("это вы", color = ZdtPalette.Green, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                cryptoLabel(state.self.cryptoId),
                style = MonoStyle.copy(fontSize = 13.sp, color = ZdtPalette.TextPrimary),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Публичный ключ: ${shortHex(state.self.publicKeyHex)}",
                style = MonoStyle.copy(fontSize = 11.sp, color = ZdtPalette.TextSecondary),
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = {
                    clipboard.setText(AnnotatedString(state.self.cryptoId))
                    copied = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                AnimatedContent(
                    targetState = copied,
                    transitionSpec = {
                        fadeIn(animationSpec = spring(stiffness = 320f)) togetherWith
                            fadeOut(animationSpec = spring(stiffness = 320f))
                    },
                    label = "copy-state",
                ) { isCopied ->
                    Text(if (isCopied) "Скопировано" else "Копировать ID")
                }
            }
        }

        MetricCard("Очистить историю", Icons.Filled.DeleteOutline, ZdtPalette.BrandYellow) {
            Text(
                "Удалить сообщения, сохранённые на этом устройстве. Идентификатор и подключения останутся.",
                color = ZdtPalette.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Очистить историю")
            }
        }

        MetricCard("Автоматическая конфигурация", Icons.Filled.Lock, ZdtPalette.BrandBlue) {
            Text(
                "Параметры применяются автоматически и не изменяются пользователем.",
                color = ZdtPalette.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(10.dp))
            ReadOnlyParam("Комната", AutoConfig.ROOM_ID)
            ReadOnlyParam("Стартовые узлы Yggdrasil", "${AutoConfig.BOOTSTRAP_PEERS.size}")
            ReadOnlyParam("Публичный каталог", "Автоматический резерв")
            ReadOnlyParam("LAN порт", AutoConfig.LAN_PORT.toString())
            ReadOnlyParam("Обнаружение LAN", "каждые ${AutoConfig.LAN_DISCOVERY_PERIOD_MS / 1000} с")
            ReadOnlyParam("HELLO", "каждые ${AutoConfig.HELLO_PERIOD_MS / 1000} с")
            ReadOnlyParam("Таймаут пира", "${AutoConfig.PEER_TIMEOUT_MS / 1000} с")
            ReadOnlyParam("Лимит истории", AutoConfig.MESSAGE_HISTORY_LIMIT.toString())
            Spacer(Modifier.height(8.dp))
            Text(
                "Ключи личных чатов вводятся отдельно для каждого собеседника и хранятся только на этом устройстве.",
                color = ZdtPalette.TextMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }

        MetricCard("Подключение", Icons.Filled.PowerSettingsNew, ZdtPalette.BrandRed) {
            Text(
                "Отключение остановит transports и фоновую службу. При следующем запуске всё подключится автоматически.",
                color = ZdtPalette.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                Text("Отключиться")
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить историю?") },
            text = { Text("Все сообщения на этом устройстве будут удалены. Это действие нельзя отменить.") },
            confirmButton = {
                TextButton(onClick = {
                    onClear()
                    confirmClear = false
                }) {
                    Text("Очистить", color = ZdtPalette.BrandRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Отмена")
                }
            },
        )
    }
}

@Composable
private fun ReadOnlyParam(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.size(10.dp))
        Text(
            value,
            style = MonoStyle.copy(fontSize = 11.sp, color = ZdtPalette.TextPrimary),
        )
    }
}

/** Экран профиля: имя, статус, аватар, живой предпросмотр и сохранение. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    state: ChatUiState,
    onSave: (name: String, status: String, avatarBase64: String) -> Unit,
    onPickAvatar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var name by rememberSaveable { mutableStateOf(state.me.displayName) }
    var status by rememberSaveable { mutableStateOf(state.me.statusText) }
    val colors = MaterialTheme.colorScheme
    val draftName = name.trim()
    val draftStatus = status.trim()
    val dirty = draftName != state.me.displayName || draftStatus != state.me.statusText

    // Смена аватара не сбрасывает несохранённое имя и статус.
    LaunchedEffect(state.me.displayName, state.me.statusText) {
        name = state.me.displayName
        status = state.me.statusText
    }

    val previewMessage = ChatMessage(
        id = "profile-preview",
        authorKeyHex = state.self.publicKeyHex,
        authorCryptoId = state.self.cryptoId,
        authorRole = state.self.role,
        text = "Привет! Это пример сообщения.",
        timestampMs = remember { System.currentTimeMillis() },
        outgoing = false,
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(
                containerColor = colors.surfaceContainerLow,
                contentColor = ZdtPalette.TextPrimary,
            ),
            border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.24f)),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.13f), Color.Transparent)))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(modifier = Modifier.size(108.dp)) {
                    Avatar(
                        base64 = state.me.avatarBase64,
                        name = name.ifEmpty { state.me.displayName },
                        accent = ZdtPalette.BrandRed,
                        size = 108.dp,
                    )
                    SmallCameraButton(onClick = onPickAvatar, modifier = Modifier.align(Alignment.BottomEnd))
                }
                Spacer(Modifier.height(12.dp))
                Text(draftName.ifEmpty { "Пользователь" }, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (draftStatus.isNotEmpty()) {
                    Text(draftStatus, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(10.dp))
                RoleChip(label = state.self.role.label, accent = state.self.role.color())
            }
        }

        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Имя") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = ZdtPalette.TextPrimary,
                unfocusedTextColor = ZdtPalette.TextPrimary,
                cursorColor = ZdtPalette.BrandRed,
                focusedBorderColor = ZdtPalette.BrandRed,
                unfocusedBorderColor = ZdtPalette.Border,
                focusedContainerColor = ZdtPalette.SurfaceAlt,
                unfocusedContainerColor = ZdtPalette.SurfaceAlt,
            ),
        )
        OutlinedTextField(
            value = status,
            onValueChange = { status = it.take(120) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Статус") },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = ZdtPalette.TextPrimary,
                unfocusedTextColor = ZdtPalette.TextPrimary,
                cursorColor = ZdtPalette.BrandRed,
                focusedBorderColor = ZdtPalette.BrandRed,
                unfocusedBorderColor = ZdtPalette.Border,
                focusedContainerColor = ZdtPalette.SurfaceAlt,
                unfocusedContainerColor = ZdtPalette.SurfaceAlt,
            ),
        )

        Button(
            onClick = { onSave(draftName, draftStatus, state.me.avatarBase64) },
            enabled = draftName.isNotEmpty() && dirty,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Сохранить профиль")
        }

        Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Как вас видят в чате", style = MaterialTheme.typography.titleMedium)
                MessageCard(
                    message = previewMessage,
                    peerName = draftName.ifEmpty { "Пользователь" },
                    avatarBase64 = state.me.avatarBase64,
                )
            }
        }
        NetworkRelaySettings()
    }
}

@Composable
private fun SmallCameraButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val buttonSize by animateDpAsState(
        targetValue = 38.dp,
        animationSpec = spring(stiffness = 320f, dampingRatio = 0.74f),
        label = "camera-size",
    )
    androidx.compose.material3.SmallFloatingActionButton(
        onClick = onClick,
        modifier = modifier.size(buttonSize),
        containerColor = ZdtPalette.BrandRed,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    ) {
        Icon(Icons.Filled.CameraAlt, contentDescription = "Выбрать аватар")
    }
}

/** Экран «Поддержка» оставлен для совместимости; вкладки теперь ведут в профиль. */
@Composable
fun SupportScreen(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionTitle("Поддержка")

        MetricCard("ZDT Чат", Icons.Filled.Info, ZdtPalette.BrandRed) {
            Text(
                "Версия ${AutoConfig.APP_VERSION}",
                style = MonoStyle.copy(fontSize = 12.sp, color = ZdtPalette.TextSecondary),
            )
        }

        MetricCard("Частые вопросы", Icons.Filled.Info, ZdtPalette.BrandBlue) {
            FaqItem(
                "Почему нет настроек?",
                "Параметры сети и роли подбираются автоматически. Вручную менять здесь нечего.",
            )
            Spacer(Modifier.height(10.dp))
            FaqItem(
                "Откуда пиры?",
                "Список пиров строится по подписанным кадрам, полученным через YGG и LAN. Настройки не нужны.",
            )
            Spacer(Modifier.height(10.dp))
            FaqItem(
                "Как подтвердить личность?",
                "crypto_id вычисляется из публичного ключа, а каждый кадр подписан автором. Подмена author недоступна.",
            )
        }

        MetricCard("О чате", Icons.Filled.Info, ZdtPalette.Teal) {
            Text(
                "Чат предназначен только для сообщества ZDT-D. Общий канал без сервера и без пользовательских настроек.",
                color = ZdtPalette.TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun FaqItem(question: String, answer: String) {
    Column {
        Text(question, color = ZdtPalette.TextPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(3.dp))
        Text(answer, color = ZdtPalette.TextSecondary, style = MaterialTheme.typography.bodyMedium)
    }
}
