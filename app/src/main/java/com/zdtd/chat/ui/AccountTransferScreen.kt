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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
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
        TransferLimits()
        Text("Запишите 12 слов по порядку и храните их в безопасном месте. Не отправляйте их никому: знающий эти слова может войти под вашей сетевой личностью.")
        Text("На чистой установке при первом запуске выберите «Восстановить по 12 словам».")
        OutlinedButton(onClick = { showPhrase = !showPhrase }, enabled = secure) {
            Text(if (showPhrase) "Скрыть слова" else "Показать 12 слов")
        }
        if (secure && showPhrase) {
            val words = vm.currentMnemonic()
            if (YggCryptoEngine.isValidMnemonic12(words)) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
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
    var existingUsable by remember { mutableStateOf(false) }

    fun closeRestore() {
        entry.clear()
        showInput = false
        restoring = false
        feedback = null
    }

    fun save(restore: Boolean) {
        if (busy) return
        val input = if (restore) entry.read() else ""
        busy = true
        feedback = null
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
    AccountPane(
        title = if (restoring) "Восстановление аккаунта" else "Добро пожаловать в ZDT Chat",
        onBack = if (restoring && !busy) ::closeRestore else null,
    ) {
        if (restoring && secure) {
            TransferLimits()
            Text("Введите 12 английских слов в исходном порядке через пробел.")
            MnemonicEntryField(entry, showInput, !busy) { feedback = null }
            TextButton(onClick = { showInput = !showInput }, enabled = !busy) {
                Text(if (showInput) "Скрыть введённые слова" else "Показать введённые слова")
            }
            Button(onClick = { save(restore = true) }, enabled = !busy && entry.hasInput) {
                Text("Восстановить аккаунт")
            }
        } else {
            Text("Создайте новую сетевую личность или восстановите прежнюю на этом устройстве.")
            Button(onClick = { save(restore = false) }, enabled = !busy) {
                Text("Создать новый аккаунт")
            }
            OutlinedButton(onClick = {
                feedback = null
                restoring = true
            }, enabled = secure && !busy) {
                Text("Восстановить по 12 словам")
            }
        }
        feedback?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (existingUsable && !busy) {
            TextButton(onClick = {
                entry.clear()
                showInput = false
                ready()
            }) { Text("Открыть сохранённый аккаунт") }
        }
    }
}

@Composable
private fun TransferLimits() {
    Text("12 слов восстанавливают только сетевую личность. Профиль, ключи чатов и история не переносятся.")
    Text("Старый чат использует ту же сетевую личность, даже в фоне. Перед восстановлением принудительно остановите чат на старом устройстве и не запускайте оба одновременно.")
}

@Composable
private fun AccountPane(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            onBack?.let {
                IconButton(onClick = it) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                }
            }
            Text(title, style = MaterialTheme.typography.headlineSmall)
        }
        content()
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
    Surface(color = colors.surfaceVariant, shape = MaterialTheme.shapes.medium) {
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

    // Also blocks hardware-keyboard clipboard shortcuts, not just the visible context menu.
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
