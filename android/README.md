# Sloppie: eigen spraakassistent voor de Pixel Tablet

Roep **"Hé Sloppie"** en zeg wat er moet gebeuren. De app luistert op de achtergrond (ook als je
Home Assistant-dashboard voorin staat of het scherm uit is), stuurt je opdracht naar Claude, en
Claude bedient zelf je huis via Home Assistant. Het antwoord wordt hardop uitgesproken.

## Hoe het werkt
1. `LuisterService` is een voorgrondservice met microfoon. Hij gebruikt de spraakherkenning van
   Android zelf (op het apparaat, Nederlands) en luistert continu naar het wekwoord (`Wekwoord.kt`).
2. Hoort hij "Hé Sloppie …", dan gaat de opdracht naar `ClaudeBrein` (Claude Opus 5.5, via de
   officiële Anthropic Java-SDK). Claude heeft drie gereedschappen: `zoek_apparaten`,
   `lees_status` en `bedien`, plus zoeken op het web voor algemene vragen.
3. `HomeAssistant.kt` voert die gereedschappen uit op de REST-API van je eigen Home Assistant in huis.
4. Het antwoord wordt voorgelezen met de Nederlandse stem van Android. Eindigt het met een vraag,
   dan luistert Sloppie meteen naar je antwoord (zonder wekwoord).

Alleen het wekwoord zeggen kan ook: je hoort een piepje en dan zeg je de opdracht.

## Wat Sloppie kan (zoals andere spraakassistenten)
- **Huis bedienen** via Home Assistant: lampen, schakelaars, media, volume, thermostaat, gordijnen, stofzuiger, scènes, scripts.
- **Timers, wekkers en herinneringen** op de tablet zelf ("timer van 10 minuten voor de pizza", "wek me morgen om 7 uur",
  "herinner me om 8 uur aan de vuilnisbak"), met alarmgeluid; ze blijven bewaard na een herstart.
  "Hoe lang nog?" en "stop de timer" werken ook.
- **Boodschappenlijst en agenda** via Home Assistant (to-do- en agenda-entiteiten), en het **weer**.
- **Algemene vragen**: feiten, rekenen, omrekenen, recepten, vertalen, nieuws (met zoeken op het web).
- **Meteen, zonder internet**: "stop", "laat maar", "hoe laat is het", "welke dag is het", "stop met luisteren".
- **Doorvragen**: eindigt Sloppie met een vraag, dan luistert hij direct verder. Optioneel *doorpraten* na elk antwoord.
- **Zwevend kaartje** boven het dashboard met wat hij hoorde (live) en wat hij antwoordt; tik erop om hem stil te zetten.
- **Ducking**: ander geluid van de tablet gaat zachter terwijl Sloppie praat.
- **Privacy**: "Microfoon uit" in de melding (of zeg "stop met luisteren").
- **Eigen afspraken en routines** in gewone taal, bv. "Als ik goedenacht zeg: alle lampen uit".
- **Stem kiezen** met voorbeeld, plus snelheid, toonhoogte en volume ("praat eens wat harder" werkt ook).

## De stem
Sloppie gebruikt de neurale Nederlandse stemmen van Google Spraakservices die op de Pixel staan:
natuurlijk, snel en offline. Standaard kiest hij automatisch de hoogste kwaliteit Nederlandse stem; in de app
kun je alle stemmen laten horen en een andere kiezen. Meer stemmen: Instellingen → Systeem → Talen →
Tekst-naar-spraak → Google → Nederlands → download in hoge kwaliteit.

## Installeren
1. Open op de tablet de release **sloppie** van deze repository en tik op `sloppie.apk`
   (sta "installeren uit onbekende bron" toe voor je browser).
2. Open Sloppie, vul in: Home Assistant-adres (bv. `http://192.168.1.10:8123`), een langlevend
   toegangstoken, je Claude API-sleutel. Tik **Opslaan**, dan **Start luisteren**.
3. Sta de microfoon en meldingen toe en tik **Batterijbeperking uitzetten**.
4. Daarna kun je gewoon je dashboard openen; Sloppie blijft luisteren (melding "Sloppie" in de balk).

## Zelf bouwen
`cd android && ./gradlew assembleRelease` (Android SDK nodig). Tests: `./gradlew testReleaseUnitTest`.

De app is ondertekend met `sloppie-debug.keystore` (een bewust openbare test-sleutel) zodat
updates over de oude versie heen installeren. Alleen geschikt om zelf te installeren, niet voor de Play Store.
