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
