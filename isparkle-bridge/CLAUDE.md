# CLAUDE.md – iSparkle Bridge

Lees eerst **OVERDRACHT.md** (status, bouwen, adb, architectuur, protocol, open punten).

Kort:
- Android-app (Kotlin) die iSparkle-kerstverlichting via BLE aan Home Assistant (MQTT) koppelt, op een Pixel Tablet naast Fully Kiosk.
- Werk alleen in deze map (`isparkle-bridge/`); de rest van de repo is een ander project.
- Bouwen: `gradlew :core:test` en `gradlew :app:assembleRelease` (JDK 17+, Android SDK 35; `local.properties` met `sdk.dir`).
- Live log van de tablet: `adb logcat -s iSparkleBridge`.
- Alles in de app/docs in het Nederlands. Geen geheimen in code of log. Geen code kopiëren uit Gaben5224/iSparkle (alleen protocolfeiten).
- Protocollogica hoort in `core/` met unit tests (nep-transport in `core/src/test/.../FakeTransport.kt`).
