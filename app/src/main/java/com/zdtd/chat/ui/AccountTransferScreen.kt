package com.zdtd.chat.ui

import android.content.Context
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Key
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.engine.YggCryptoEngine
import com.zdtd.chat.ChatViewModel
import com.zdtd.chat.store.AccountIdentity
import com.zdtd.chat.store.AccountIdentity.SaveResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AccountTransferScreen(vm: ChatViewModel, onBack: () -> Unit) {
    val secure = rememberSecureAccountWindow()
    var showPhrase by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { showPhrase = false }
    BackHandler(enabled = showPhrase) { showPhrase = false }

    AccountPane("Перенос аккаунта", onBack = {
        showPhrase = false
        onBack()
    }) {
        val colors = MaterialTheme.colorScheme
        TransferLimits()
        HorizontalDivider(color = colors.outlineVariant)
        AccountSectionTitle("Фраза восстановления", Icons.Filled.Key)
        Text("Запишите 12 слов по порядку и храните их в безопасном месте. Не отправляйте их никому: знающий эти слова может войти под вашей сетевой личностью.",
            style = MaterialTheme.typography.bodyMedium)
        Text("На чистой установке при первом запуске выберите «Восстановить по 12 словам».",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        OutlinedButton(onClick = { showPhrase = !showPhrase }, enabled = secure,
            shape = MaterialTheme.shapes.small, colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.secondary),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (showPhrase) "Скрыть слова" else "Показать 12 слов")
        }
        Text("Слова автоматически скрываются, когда приложение уходит в фон.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (secure && showPhrase) {
            val words = vm.currentMnemonic()
            if (YggCryptoEngine.isValidMnemonic12(words)) {
                Surface(color = colors.surfaceContainerLow, contentColor = colors.onSurface, shape = MaterialTheme.shapes.small) {
                    Text(
                        text = words.mapIndexed { index, word -> "${index + 1}. $word" }.joinToString("\n"),
                        modifier = Modifier.fillMaxWidth().padding(16.dp).clearAndSetSemantics { },
                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            } else {
                Text("У этой сетевой личности нет совместимой фразы из 12 слов.")
            }
        }
    }
}

@Composable
fun AccountOnboardingScreen(onReady: () -> Unit) {
    val context = LocalContext.current
    val identity = remember(context) { AccountIdentity(context) }
    val ready by rememberUpdatedState(onReady)
    val scope = rememberCoroutineScope()
    val secure = rememberSecureAccountWindow()
    var restoring by remember { mutableStateOf(false) }
    val entry = remember { MnemonicEntry() } // The draft lives only in the unsaved native field.
    var showInput by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var feedbackError by remember { mutableStateOf(false) }
    var existingUsable by remember { mutableStateOf(false) }

    fun closeRestore() {
        entry.clear()
        showInput = false
        restoring = false
        feedback = null
        feedbackError = false
    }

    fun save(restore: Boolean) {
        if (busy) return
        val input = if (restore) entry.read() else ""
        busy = true
        feedback = null
        feedbackError = false
        scope.launch {
            val (result, usable) = withContext(Dispatchers.IO) {
                val result = if (restore) identity.restore(input) else identity.create()
                result to (result == SaveResult.ALREADY_EXISTS && identity.exists())
            }
            busy = false
            existingUsable = usable
            feedback = when (result) {
                SaveResult.SAVED -> null
                SaveResult.INVALID_PHRASE -> "Проверьте написание и порядок всех 12 английских слов."
                SaveResult.ALREADY_EXISTS -> if (usable) {
                    "На этом устройстве уже есть аккаунт. Он не изменён."
                } else {
                    "Не удалось прочитать существующий файл аккаунта. Он не изменён."
                }
                SaveResult.STORAGE_ERROR -> "Не удалось сохранить аккаунт. Проверьте свободное место и попробуйте ещё раз."
            }
            feedbackError = result == SaveResult.INVALID_PHRASE || result == SaveResult.STORAGE_ERROR ||
                (result == SaveResult.ALREADY_EXISTS && !usable)
            if (result == SaveResult.SAVED) {
                entry.clear()
                showInput = false
                ready()
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        entry.clear()
        showInput = false
    }
    BackHandler(enabled = restoring || busy) { if (!busy) closeRestore() }
    val status: @Composable () -> Unit = {
        feedback?.let { message ->
            val colors = MaterialTheme.colorScheme
            Surface(shape = MaterialTheme.shapes.medium,
                color = if (feedbackError) colors.errorContainer else colors.secondaryContainer,
                contentColor = if (feedbackError) colors.onErrorContainer else colors.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth()) {
                Text(message, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (existingUsable && !busy) {
            TextButton(onClick = {
                entry.clear()
                showInput = false
                ready()
            }) { Text("Открыть сохранённый аккаунт") }
        }
    }
    if (!restoring || !secure) {
        AccountWelcome(creating = busy, canRestore = secure, onCreate = { save(restore = false) }, onRestore = {
            feedback = null
            restoring = true
        }, status = status)
    } else AccountPane(title = "Восстановление аккаунта", onBack = if (busy) null else ::closeRestore) {
        val colors = MaterialTheme.colorScheme
        AccountSectionTitle("Фраза восстановления", Icons.Filled.Key)
        Text("Введите 12 английских слов в исходном порядке через пробел.", style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant)
        MnemonicEntryField(entry, showInput, !busy) { feedback = null }
        TextButton(onClick = { showInput = !showInput }, enabled = !busy, shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.textButtonColors(contentColor = colors.secondary), modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (showInput) "Скрыть введённые слова" else "Показать введённые слова")
        }
        status()
        Button(onClick = { save(restore = true) }, enabled = !busy && entry.hasInput,
            shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (busy) "Восстанавливаем…" else "Восстановить аккаунт")
        }
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant)
        TransferLimits()
    }
}

@Composable
private fun TransferLimits() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AccountSectionTitle("Что переносится", Icons.Filled.Devices)
        Text("12 слов восстанавливают только сетевую личность. Профиль, ключи чатов и история не переносятся.",
            style = MaterialTheme.typography.bodyMedium)
        Text("Старый чат использует ту же сетевую личность, даже в фоне. Перед восстановлением принудительно остановите чат на старом устройстве и не запускайте оба одновременно.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AccountSectionTitle(title: String, icon: ImageVector) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(20.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    }
}

@Composable
private fun AccountPane(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier = Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
        Column(Modifier.navigationBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(color = colors.surfaceContainerLow, contentColor = colors.onSurface) {
                Box(Modifier.fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.Center) {
                    Row(Modifier.widthIn(max = 500.dp).fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        onBack?.let {
                            IconButton(onClick = it) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад") }
                        }
                        Text(title, style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = if (onBack == null) 12.dp else 4.dp, vertical = 4.dp).semantics { heading() })
                    }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

/** Sensitive content is never composed before the Activity window has FLAG_SECURE. */
@Composable
private fun rememberSecureAccountWindow(): Boolean {
    val window = LocalActivity.current?.window
    var secure by remember(window) { mutableStateOf(false) }
    DisposableEffect(window) {
        val alreadySecure = window != null && window.attributes.flags and FLAG_SECURE != 0
        if (!alreadySecure) window?.addFlags(FLAG_SECURE)
        secure = window != null && window.attributes.flags and FLAG_SECURE != 0
        onDispose { if (!alreadySecure) window?.clearFlags(FLAG_SECURE) }
    }
    return secure
}

@Composable
private fun MnemonicEntryField(entry: MnemonicEntry, visible: Boolean, enabled: Boolean, onChange: () -> Unit) {
    val change by rememberUpdatedState(onChange)
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerLow, shape = MaterialTheme.shapes.small, border = BorderStroke(1.dp, colors.outline)) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
            factory = { context ->
                MnemonicEditText(context).apply {
                    entry.field = this
                    doAfterTextChanged {
                        entry.hasInput = !it.isNullOrBlank()
                        change()
                    }
                }
            },
            onRelease = {
                entry.clear()
                entry.field = null
            },
            update = { field ->
                field.isEnabled = enabled
                field.setTextColor(colors.onSurfaceVariant.toArgb())
                field.setHintTextColor(colors.onSurfaceVariant.toArgb())
                field.showPhrase(visible)
            },
        )
    }
}

private class MnemonicEntry {
    var field: MnemonicEditText? = null
    var hasInput by mutableStateOf(false)

    fun read(): String = field?.text?.toString().orEmpty()

    fun clear() {
        field?.showPhrase(false)
        field?.text?.clear()
    }
}

private class MnemonicEditText(context: Context) : EditText(context) {
    init {
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        filters = arrayOf(InputFilter.LengthFilter(256))
        hint = "12 английских слов"
        textSize = 16f
        background = null
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        setFreezesText(false)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        isLongClickable = false
        customSelectionActionModeCallback = NoMnemonicMenu
        customInsertionActionModeCallback = NoMnemonicMenu
        setOnDragListener { _, _ -> true }
        transformationMethod = PasswordTransformationMethod.getInstance()
    }

    // Блокирует и горячие клавиши буфера обмена, а не только видимое контекстное меню.
    override fun onTextContextMenuItem(id: Int): Boolean = false

    fun showPhrase(visible: Boolean) {
        if (visible == (transformationMethod == null)) return
        importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_NO else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
        setSelection(length())
    }
}

private object NoMnemonicMenu : ActionMode.Callback {
    override fun onCreateActionMode(mode: ActionMode, menu: Menu) = false
    override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
    override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = false
    override fun onDestroyActionMode(mode: ActionMode) = Unit
}
