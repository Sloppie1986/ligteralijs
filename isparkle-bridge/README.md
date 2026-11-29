# iSparkle Bridge

Android-app voor de **Pixel Tablet** die als achtergronddienst via Bluetooth LE verbonden blijft
met de iSparkle-kerstverlichting (Noshado NS-BT-LED) en de lampjes bedient op commando van
**Home Assistant** (MQTT met discovery). Fully Kiosk blijft gewoon het dashboard op de voorgrond.

| Wat | Waar |
| --- | --- |
| Kant-en-klare APK (ondertekend met debug-sleutel) | [`release/iSparkleBridge-1.0.0.apk`](release/) + `.sha256` |
| Installatie op de tablet | [`docs/INSTALLATIE.md`](docs/INSTALLATIE.md) |
| Testplan met de echte lampjes | [`docs/TESTPLAN.md`](docs/TESTPLAN.md) |
| Aannames en wat niet getest kon worden | [`docs/AANNAMES.md`](docs/AANNAMES.md) |
| Home Assistant-automatisering | [`homeassistant/kerstboom_automatisering.yaml`](homeassistant/kerstboom_automatisering.yaml) |

## Bouwen (command line, geen Android Studio nodig)

Nodig: JDK 17 of nieuwer en de Android SDK (platform 35, build-tools 35.0.0).

```sh
# eenmalig: SDK-pad opgeven
echo "sdk.dir=/pad/naar/android-sdk" > local.properties    # of: export ANDROID_HOME=...

./gradlew :core:test            # unit tests van protocol en toestandsbeheer
./gradlew :app:assembleRelease  # APK: app/build/outputs/apk/release/app-release.apk
```

De release-APK wordt ondertekend met `signing/debug.keystore`. Dat is een **standaard Android-debugsleutel**
(wachtwoord `android`, alias `androiddebugkey`): geen geheim. Hij staat in de repository zodat een
nieuwe versie die je zelf bouwt over de geïnstalleerde versie heen kan, zonder dat je instellingen
kwijtraakt. Wil je een eigen sleutel, vervang dan dat bestand (en installeer één keer opnieuw).

## Opbouw

```
core/  (pure Kotlin, geen Android → gewone unit tests)
  protocol/Commands.kt        commando's bouwen: PW1/frames/PT0000000000000, PW0, TM1, SP
  protocol/Replies.kt         antwoorden opschonen en herkennen (NNAK / afgewezen / niet van ons)
  protocol/ProtocolSession.kt volgnummer per verbinding, strikt één commando tegelijk, 5 s ack-time-out
  transport/BleTransport.kt   interface voor Bluetooth (Android-implementatie + nep-transport in tests)
  control/LightController.kt  gewenste vs. bevestigde toestand, herverbinden met backoff, heartbeat
  ha/HaMapping.kt             MQTT-topics, discovery, HA-commando's ⇄ toestand
app/   (Android)
  ble/AndroidBleTransport.kt  android.bluetooth: scannen, verbinden, notificaties, schrijven
  service/BridgeService.kt    voorgronddienst (connectedDevice), vaste melding, wake lock
  service/BootReceiver.kt     start na herstart en na een app-update
  mqtt/MqttBridge.kt          Eclipse Paho, eigen herverbindlus, Last Will
  http/LocalHttpServer.kt     optionele noodroute (poort 8765, header X-Bridge-Key)
  settings/Settings.kt        instellingen; MQTT-wachtwoord en HTTP-sleutel in EncryptedSharedPreferences
  ui/                         status, bediening, instellingen, diagnose (alles Nederlands)
```

**Keuze Bluetooth-bibliotheek:** de ingebouwde `android.bluetooth`-API, geen Nordic-library. Het protocol
is klein (één service, schrijven zonder antwoord, één notificatie) en de lastige delen (één operatie
tegelijk, time-outs, herverbinden) zitten toch al in de eigen, geteste `core`-laag. Zo blijft de APK
klein (~330 KB) en is er geen extra afhankelijkheid om bij te houden.

**Robuustheid in het kort:** alle Bluetooth-werk loopt in één coroutine, dus nooit twee commando's
tegelijk. Een commando is pas klaar na `NNAK`. Bij time-out, afwijzing of verbroken verbinding:
verbinding sluiten → backoff (1, 2, 5, 10, 30 s, max 30 s) → opnieuw verbinden (volgnummer weer 00)
→ klok synchroniseren → gewenste toestand opnieuw sturen. Home Assistant krijgt de toestand pas
terug als de lampjes hem bevestigd hebben.

## Protocolbron

Het protocol is afgeleid uit de onafhankelijke remote
[Gaben5224/iSparkle](https://github.com/Gaben5224/iSparkle) (`mobile/protocol.ts`, `mobile/bluetooth.ts`,
`mobile/App.tsx`). Daar is **geen code uit overgenomen** (licentie onbekend); alleen de protocolfeiten
(UUID's, bytevolgorde, framewaarden) zijn gebruikt in een eigen implementatie.
