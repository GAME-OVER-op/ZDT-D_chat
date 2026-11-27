# Контракт расширения мессенджера (v1.2)

Этот файл — единственный источник истины по публичным API между модулями.

## core/ChatModels.kt

```kotlin
enum class AttachmentKind { IMAGE, FILE }

data class ChatAttachment(
    val id: String,
    val name: String,
    val mime: String,
    val sizeBytes: Long,
    val chunksTotal: Int,
    val chunksReceived: Int = 0,
    val localPath: String = "",
    val kind: AttachmentKind = AttachmentKind.FILE
)

data class ChatReaction(val emoji: String, val authorKeyHex: String)

data class ChatMessage(
    ... существующие поля ...,
    val attachment: ChatAttachment? = null,
    val reactions: List<ChatReaction> = emptyList(),
    val replyToId: String = ""
)

data class ChatPeer(
    ... существующие поля ...,
    val displayName: String = "",
    val statusText: String = "",
    val avatarBase64: String = "",
    val profileVersion: Long = 0L
)
```

## core/ChatProtocol.kt

- `VALID_TYPES` дополняется: `PROFILE`, `REACTION`, `FILE`.
- Лимит текста зависит от типа: `MSG/HELLO/ACK/REACTION` — 4000 символов;
  `PROFILE/FILE` — 150 000 символов. `AutoConfig.MAX_FRAME_BYTES` = 256 000.
- Новый объект `core/FieldCodec.kt`:
  - `fun encode(fields: List<String>): String`
  - `fun decode(value: String, count: Int): List<String>?`
  Кодирует каждое поле url-safe base64 без паддинга, поля разделяет U+001E;
  битые/неполные значения → null. Чистый JVM, без Android API.

Форматы поля `text`:
- `PROFILE`: `FieldCodec.encode([displayName, statusText, avatarBase64, version])`
- `REACTION`: `FieldCodec.encode([messageId, emoji])`
- `FILE`: `FieldCodec.encode([transferId, name, mime, sizeBytes, chunkIndex, chunksTotal, chunkBase64])`

## store/ChatStore.kt

Формат файла расширяется, старые строки грузятся как раньше:
- `M|...` — добавляются поля `attachmentB64|reactionsB64|replyToB64` (в конец, limit 12);
- `A|<transferIdB64>|<received>|<pathB64>` — прогресс вложений;
- `PR|<nameB64>|<statusB64>|<avatarB64>|<version>` — профиль «я».

Методы:
```kotlin
fun addReaction(messageId: String, reaction: ChatReaction, remove: Boolean): Boolean
fun recordAttachment(transferId: String, chunksReceived: Int, total: Int, localPath: String)
fun attachments(): Map<String, ChatAttachment>
```

## ViewModel (пишет владелец интеграции)

```kotlin
data class ProfileData(
    val displayName: String = "Пользователь",
    val statusText: String = "",
    val avatarBase64: String = "",
    val version: Long = 0L
)

data class ChatUiState(
    ... существующие поля ...,
    val me: ProfileData = ProfileData()
)

class ChatViewModel {
    fun sendText(text: String)
    fun sendImage(uri: Uri)
    fun sendFile(uri: Uri)
    fun react(messageId: String, emoji: String)
    fun updateProfile(displayName: String, statusText: String, avatarBase64: String)
    fun currentMnemonic(): List<String>
    fun attachTransports(...)
    fun clearHistory()
}
```

Вложения сохраняются в `filesDir/attachments/<transferId>/<name>`, чанки —
`<transferId>/<index>.part`. Картинка определяется по mime `image/*`, отображается через BitmapFactory в UI.

## UI (Material 3 / Compose Google style)

- 4 вкладки через `NavigationBar` + `NavigationBarItem`: Главная, Статистика, Инструменты, Профиль.
- `TopAppBar` с заголовком «Общий чат», online-пилюлей и кнопкой профиля.
- Карточки сообщений — `OutlinedCard` с role-цветом обводки, `AnimatedVisibility` + spring.
- Долгое нажатие на карточку — `ModalBottomSheet` с реакциями.
- Композер — `OutlinedTextField` + `FloatingActionButton` отправки + кнопка вложения.
- Экран профиля — редактирование имени/статуса, выбор аватара, предпросмотр, сохранение.
- Все анимации — `animate*AsState`, `spring`, `AnimatedContent`, `animateItemPlacement`.
