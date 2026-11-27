# Проверка проекта

Результаты проверки на машине разработки (27 ноября 2026 г.).

## Сборка

```
export ANDROID_HOME="$HOME/.local/share/android-sdk"
export ANDROID_SDK_ROOT="$HOME/.local/share/android-sdk"
gradle :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

`BUILD SUCCESSFUL`. Release APK подписан ключом проекта (проверено `apksigner verify`: v2/v3-scheme,
один подписант).

## Тесты

54 тестов, 0 провалов:

| Класс | Тестов | Что проверяет |
|---|---:|---|
| `Ed25519Test` | 4 | эталонный вектор RFC 8032, подпись, отклонение подмены и small-order ключа |
| `ChatViewModelTest` | 11 | старт, отправка, приём MSG, ACK, реакции, личный ключ E2E, фильтрация чужих/своих кадров и будущего времени, HELLO |
| `ChatScreenTest` | 2 | главный экран: заголовок, счётчик пиров, роли, поле ввода |
| `MqttCodecTest` | 4 | MQTT CONNECT/SUBSCRIBE/PUBLISH, variable-byte length, CONNACK |
| `ChatContentCipherTest` | 1 | AES-GCM roundtrip, разный IV, отклонение подмены |
| `ConversationCipherTest` | 2 | экспорт/импорт ключа личного чата, защита от опечатки и чужого ключа |
| `FieldCodecTest` | 4 | кодирование полей PROFILE/REACTION/FILE/HISTORY |
| `ChatProtocolTest` | 9 | все типы кадров, лимиты текста, подпись, чужой room |
| `ChatStoreTest` | 17 | реакции, вложения, wire-кадры, беседы, непрочитанные, legacy-файл |

Отдельно вручную прогнан сетевой probe: два экземпляра `MqttRendezvousTransport`
через реальный публичный брокер обменялись подписанным кадром. Тест не оставлен в suite,
чтобы юнит-тесты не зависели от интернета.

`gradle :app:lintDebug` — 0 ошибок. `./gradlew --version` — wrapper Gradle 9.6.0 работает
(версия приведена в соответствие с AGP 9.4.0).

## Нативное ядро

`core/` — полные исходники Go. `bash build-core.sh` собрал `libygggram.so` из них через
NDK 30 / Go 1.25.14. В библиотеке присутствуют все 13 JNI-экспортов
`Java_com_example_engine_YggNativeCoreBridge_native*`; `.so` упакован в release APK
путь `lib/arm64-v8a/libygggram.so`.

## Ограничения проверки

- На x86-эмуляторе нативная библиотека arm64 не загружается: проверяется интерфейс и LAN-транспорт.
- Проверка связи между двумя реальными устройствами через Yggdrasil требует устройств с arm64 и выхода в сеть; в автоматических тестах она не моделируется.
- MQTT-rendezvous проверен вручную между двумя JVM-клиентами; проверка на двух телефонах (Германия/РФ) ожидает новой сборки.
