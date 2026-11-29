# Overdracht: iSparkle Bridge → Claude Code lokaal

Dit document is de overdracht van het werk dat in een Claude Code-cloudsessie is gedaan, zodat
Claude Code op de eigen pc (met de Pixel Tablet via adb en de echte lampjes) verder kan.

## 1. Doel (kort)
Android-app (Kotlin) die op een **Pixel Tablet** als voorgronddienst permanent via **Bluetooth LE**
verbonden blijft met **iSparkle-kerstverlichting** (Noshado NS-BT-LED) en de lampjes bedient op
commando van **Home Assistant** via MQTT. Fully Kiosk blijft het dashboard op de voorgrond.
Lampjes houden altijd stroom; aan/uit gaat alleen via Bluetooth-commando's.
Alles in de app, logs en documentatie is **Nederlands**.

## 2. Waar staat het
- Repository: `Sloppie1986/ligteralijs`, branch **`claude/isparkle-bridge-android-8awqcz`**, map **`isparkle-bridge/`**
  (de rest van de repo is een ander project: weer/ijs-monitor; niet aanraken).
- Geen pull request aangemaakt.

```sh
git clone https://github.com/Sloppie1986/ligteralijs.git
cd ligteralijs
git checkout claude/isparkle-bridge-android-8awqcz
cd isparkle-bridge
```

## 3. Status
| Onderdeel | Status |
| --- | --- |
| Protocol, toestandsbeheer, HA-mapping (`core/`) | Klaar, **44 unit tests groen** |
| Android-app (`app/`): BLE, dienst, MQTT, HTTP, UI | Klaar, bouwt, Android Lint 0 fouten |
| APK `release/iSparkleBridge-1.0.0.apk` (331 KB) | Gebouwd, ondertekend met `signing/debug.keystore` |
| PC-installatiepakket `release/iSparkleBridge-1.0.0-pc-installatie.zip` | Klaar (adb-scripts Windows + Mac/Linux, LEESMIJ) |
| Docs: `README.md`, `docs/INSTALLATIE.md`, `docs/TESTPLAN.md`, `docs/AANNAMES.md` | Klaar |
| HA-automatisering `homeassistant/kerstboom_automatisering.yaml` | Klaar, entity_id's **niet geverifieerd** |
| **Test op de echte lampjes / tablet** | **Nog niet gedaan** – dit is de volgende stap |

APK SHA-256 (1.0.0): `a66b5ac145570ded819583edd64b1eb4ee0281e61a099806c5f0c24b88246667`

## 4. Bouwen op de pc
Nodig: **JDK 17+** en de **Android SDK** (platform 35, build-tools 35.0.0). Makkelijkst via Android Studio
(SDK Manager), of alleen de command-line tools.

```bat
:: Windows (cmd) in isparkle-bridge\
echo sdk.dir=C\:\\Users\\<naam>\\AppData\\Local\\Android\\Sdk> local.properties
gradlew.bat :core:test
gradlew.bat :app:assembleRelease
:: APK: app\build\outputs\apk\release\app-release.apk
```

De Gradle-wrapper downloadt Gradle 8.14.3 zelf. AGP 8.13.2, Kotlin 2.2.21, coroutines 1.10.2,
Paho MQTT 1.2.5, androidx security-crypto 1.1.0.
`local.properties` staat in `.gitignore`.

> In de cloudsessie was een lokale Maven-spiegel nodig (proxyproblemen). Dat speelt op de pc **niet**;
> er staat niets daarvan in het project.

## 5. Installeren en debuggen met adb
```sh
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell pm grant nl.isparklebridge android.permission.BLUETOOTH_SCAN
adb shell pm grant nl.isparklebridge android.permission.BLUETOOTH_CONNECT
adb shell pm grant nl.isparklebridge android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +nl.isparklebridge
adb shell am start -n nl.isparklebridge/.ui.MainActivity
# daarna op de tablet: "5. Klaar – dienst starten"

adb logcat -s iSparkleBridge          # live log (zelfde regels als het Diagnose-scherm; TX/RX in ASCII + hex)
```
Het logbestand op de tablet (`files/isparkle-log.txt`) is bij de release-build niet via `run-as` te lezen.
Nodig? Bouw dan `gradlew :app:assembleDebug` (zelfde package en sleutel, dus installeerbaar over de release
heen, instellingen blijven) en gebruik `adb shell run-as nl.isparklebridge cat files/isparkle-log.txt`.
Het log staat ook in de app: **Diagnose › Delen/Kopiëren**.

Package: `nl.isparklebridge`. Pakketnaam, sleutel en versie: zie `app/build.gradle.kts`.

## 6. Architectuur (waar wat zit)
```
core/ (pure Kotlin, geen Android; unit tests met nep-transport)
  protocol/Commands.kt        PW1 + PT-frames + PT0000000000000, PW0, TM1, SP-timers, validatie
  protocol/Replies.kt         opschonen (\0 \r \n spatie), NNAK / afgewezen / niet-van-ons
  protocol/ProtocolSession.kt volgnummer per verbinding (00..99, doorlopend), één tegelijk, 5 s ack-time-out
  transport/BleTransport.kt   interface; tests: core/src/test/.../FakeTransport.kt
  control/LightController.kt  de lus: verbinden, backoff 1/2/5/10/30 s, klok + toestand na herverbinden,
                              heartbeat, diagnosecommando's, gewenst vs. bevestigd
  ha/HaMapping.kt             topics, discovery-JSON, HA-commando → toestand
app/ (Android)
  ble/AndroidBleTransport.kt  android.bluetooth; direct verbinden op opgeslagen adres, anders 8 s scan op naam
  service/BridgeService.kt    voorgronddienst type connectedDevice, melding met Aan/Uit, wake lock
  service/BootReceiver.kt     BOOT_COMPLETED + MY_PACKAGE_REPLACED (alleen als eerste start afgerond)
  mqtt/MqttBridge.kt          Paho, eigen herverbindlus, Last Will, republish op homeassistant/status=online
  http/LocalHttpServer.kt     optioneel, poort 8765, header X-Bridge-Key
  settings/Settings.kt        prefs; MQTT-wachtwoord + HTTP-sleutel in EncryptedSharedPreferences
  log/AppLog.kt               geheugen + bestand (2 × 1 MB), logcat-tag iSparkleBridge
  ui/                         MainActivity (status/bediening/eerste start), SettingsActivity, DiagnosticsActivity
```
MQTT-topics (prefix `isparkle`): `isparkle/bridge/availability`, `isparkle/kerstboom/{state,set}`,
`isparkle/kerstboom/kleur/{state,set}`, `isparkle/bluetooth/{state,attributes}`, `isparkle/klok/set`,
`isparkle/verbinden/set`. Discovery onder `homeassistant/…/<node_id>/…`. Entiteiten: `light.kerstboom`,
`select.kerstboom_kleur`, `sensor.kerstboom_bluetooth`, `button.kerstboom_klok_synchroniseren`,
`button.kerstboom_opnieuw_verbinden`.

## 7. Protocol (bron: github.com/Gaben5224/iSparkle, `mobile/protocol.ts`, `bluetooth.ts`, `App.tsx`)
- Naam in advertentie `iSparkle` (lowercase vergelijken); service staat NIET in de advertentie.
- Service `6e400001-b5a3-f393-e0a9-e50e24dcca9e`, TX `…0002…` (write without response), RX `…0003…` (notify, vóór eerste commando aan).
- Frame = 2-cijferig volgnummer + ASCII-commando, ≤ 20 bytes. Antwoord `NNAK`.
- Aan = `PW1`, frames, `PT0000000000000`. Frame = `PT` + kleur(`11` warm / `10` multi) + fade(`2`/`1`) + a(2) + t(3) + b(2) + u(3).
- **Uit = `PW0`** (zo doet de referentie-app het; op de echte lampjes nog niet getest; instelbaar).
- Effecten: Vast (L,0,L,0), Knipperen (L,12,0,12), Strobo (L,4,0,8), Puls fade (0,50,0,50), Afwisselend, Twinkelen.
- Klok `TM1jjjjmmdduummss`; timers `SP1/SP3+HHMMHHMM`, wissen `SP200000000`/`SP400000000`.
- **Regel:** licentie van die repo onbekend → **geen code kopiëren**, alleen protocolfeiten gebruiken.

## 8. Openstaande punten / volgende stappen (in volgorde)
1. **Testplan uitvoeren met de echte lampjes** (`docs/TESTPLAN.md`). Vooral:
   - werkt `PW0` als uit? (anders in Diagnose varianten proberen en in Instellingen zetten)
   - verbreekt het kastje zelf de verbinding na stilte, en na hoe lang?
   - herstel na stroom eraf/erop; geeft opnieuw sturen van de toestand een zichtbare hapering?
   - direct verbinden op opgeslagen adres: zie je steeds `Direct verbinden mislukt` (random adres)?
   - scannen met scherm uit (Fully-screensaver)
   - herstart tablet → komt de dienst vanzelf terug?
2. **HA-entity_id's verifiëren**: er bestaan twee lampen met de naam "Woonkamer"; de YAML gaat uit van
   `light.woonkamer_2`, `light.keuken`, `light.eettafel`, `light.kerstboom`.
3. Bevindingen verwerken (standaardwaarden aanpassen, bugs fixen), unit tests bijwerken.
4. Nieuwe release maken (zie §9).
5. Eventueel later: timers (SP) in de UI, effectsnelheid, eigen release-sleutel.

## 9. Release-procedure
1. `app/build.gradle.kts`: `versionCode` +1, `versionName` ophogen.
2. `gradlew :core:test :app:assembleRelease`
3. Kopieer naar `release/iSparkleBridge-<versie>.apk`, maak `.sha256` (`certutil -hashfile <apk> SHA256` of `sha256sum`).
4. Werk het pc-installatiepakket bij (zip met APK, sha256, `installeren-windows.bat`, `installeren-mac-linux.sh`,
   `LEESMIJ.txt`, YAML, TESTPLAN) – de scripts verwijzen naar de APK-bestandsnaam, pas die aan.
5. Altijd met dezelfde `signing/debug.keystore` ondertekenen, anders kan de update niet over de oude heen.

## 10. Afspraken / regels
- UI, logs en documentatie in het **Nederlands**.
- **Geen wachtwoorden of sleutels** in code of log. (`signing/debug.keystore` is de standaard
  Android-debugsleutel, bewust in de repo – geen geheim.)
- Geen protocoldetails verzinnen: onbekend = als gok markeren en instelbaar/testbaar maken.
- Geen code uit Gaben5224/iSparkle kopiëren.
- APK klein houden (geen Compose/AppCompat; nu ~330 KB).
- Alleen werken in `isparkle-bridge/`.
