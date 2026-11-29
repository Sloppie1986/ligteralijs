# Installatie op de Pixel Tablet

## 0. Vooraf
- De officiële iSparkle-app, de oude webpagina en je telefoon mogen **niet** met de lampjes verbonden
  zijn. Het kastje accepteert maar één verbinding tegelijk. Sluit de officiële app helemaal af
  (of zet Bluetooth op de telefoon even uit).
- Controleer de SHA-256 van de APK als je wilt:
  `sha256sum iSparkleBridge-1.0.0.apk` → moet gelijk zijn aan `iSparkleBridge-1.0.0.apk.sha256`.

## 1. Sideloaden
1. Zet `iSparkleBridge-1.0.0.apk` op de tablet (bijvoorbeeld via Google Drive, een USB-stick, of
   `adb install iSparkleBridge-1.0.0.apk` vanaf een computer met USB-foutopsporing).
2. Open het bestand op de tablet. Android vraagt om **installeren uit onbekende bron toe te staan**
   voor de app waarmee je het opent (Bestanden/Drive/Chrome). Sta dat toe; je kunt het daarna weer uitzetten.
3. Play Protect kan waarschuwen omdat de app niet uit de Play Store komt en met een debug-sleutel
   ondertekend is. Kies *Toch installeren* (of *Meer informatie › Toch installeren*).

> Staat Fully Kiosk in kioskmodus met een app-vergrendeling? Verlaat de kioskmodus tijdelijk
> (Fully-menu › *Exit*/*Kiosk-modus uit*, of via de Fully Remote Admin), anders kun je de
> installatie en de app niet openen.

## 2. Eerste start (belangrijk: één keer openen!)
Open **iSparkle Bridge**. Een app die nog nooit geopend is, staat bij Android als "gestopt" en krijgt
dan geen melding na een herstart. Het hoofdscherm toont een blok *Eerste start – stap voor stap*:

1. **Bluetooth-toestemming** → *Apparaten in de buurt* → Toestaan.
2. **Meldingen toestaan** → nodig voor de vaste melding van de dienst.
3. **Batterijoptimalisatie uitzetten** → kies *Toestaan* (de app mag dan op de achtergrond blijven draaien).
   Controleer daarna ook: Android-instellingen › Apps › iSparkle Bridge › *App-batterijgebruik* →
   **Onbeperkt**.
4. **Bluetooth aanzetten** (als dat nog niet zo was).
5. **Klaar – dienst starten.** Er verschijnt een vaste melding *"iSparkle verbinden…"* en na een
   paar seconden *"iSparkle verbonden"*.

De app zoekt de eerste keer ~8 s naar een apparaat met de naam **iSparkle**, onthoudt het adres en
verbindt daarna direct. De *APP code* op het kastje ("Tuin") is niet nodig.

## 3. MQTT / Home Assistant
In de app: **Instellingen**:
- *MQTT gebruiken* aan
- Broker: het IP-adres van je MQTT-broker (dezelfde die Zigbee2MQTT gebruikt, vaak het IP van Home Assistant)
- Poort 1883, gebruikersnaam en wachtwoord van een MQTT-gebruiker (in HA: *Mosquitto broker* add-on
  gebruikt normaal je HA-gebruikers, of maak een aparte gebruiker `isparkle`)
- Topic-prefix: `isparkle` (standaard), discovery-prefix: `homeassistant`
- **Opslaan**. Op het hoofdscherm moet *MQTT: Verbonden met …* staan.

In Home Assistant verschijnt automatisch het apparaat **Kerstboom** (Instellingen › Apparaten en
diensten › MQTT) met:
- `light.kerstboom` – aan/uit, helderheid (10–100 %), effecten Vast/Knipperen/Strobo/Puls/Afwisselend/Twinkelen
- `select.kerstboom_kleur` – Warm wit / Meerkleurig
- `sensor.kerstboom_bluetooth` – verbonden, verbinden, bezet, niet_gevonden, fout, … (met attributen
  zoals laatste commando en antwoord)
- `button.kerstboom_klok_synchroniseren`, `button.kerstboom_opnieuw_verbinden`

Als de app wegvalt, zet de broker (Last Will) alles op *niet beschikbaar*.

Daarna: de automatisering uit `homeassistant/kerstboom_automatisering.yaml` toevoegen (uitleg staat
bovenin dat bestand; controleer de entity_id's).

## 4. Naast Fully Kiosk laten draaien
- Zet Fully Kiosk weer op de voorgrond. De dienst draait los daarvan; de vaste melding blijft staan.
- Gebruik je in Fully *Kiosk Mode* met beperkte apps, dan hoeft iSparkle Bridge daar niet in te staan;
  alleen om de app te openen moet je Fully even verlaten.
- Kijk in Fully bij de instellingen (Power/Device Management) of er een optie actief is die andere
  apps afsluit of de tablet herstart; laat iSparkle Bridge daarbuiten of zet die optie uit.
- De tablet staat in het laaddock: Android gaat dan niet in Doze. De app houdt bovendien een
  *partial wake lock* zolang de dienst draait (kost op netstroom niets).

## 5. Controleren dat hij na een herstart vanzelf terugkomt
1. Zet in de app *Instellingen › Automatisch starten na herstart* aan (standaard aan).
2. Herstart de tablet (aan/uit-knop › Opnieuw opstarten). Ontgrendel hem als dat nodig is.
3. Binnen ~1 minuut na het ontgrendelen hoort de melding *"iSparkle verbonden"* te verschijnen,
   en in HA `sensor.kerstboom_bluetooth` = `verbonden`.
4. In *Diagnose* staat in het log `BOOT_COMPLETED: dienst automatisch starten`.

> Heeft de tablet een pincode/patroon? Dan komt `BOOT_COMPLETED` pas **na de eerste ontgrendeling**.
> Zonder schermvergrendeling gaat het direct.

## 6. Bijwerken
Een nieuwe APK die met dezelfde `signing/debug.keystore` is ondertekend kun je er gewoon overheen
installeren; instellingen blijven bewaard en de dienst start vanzelf opnieuw (`MY_PACKAGE_REPLACED`).

## 7. Noodroute zonder MQTT (optioneel)
*Instellingen › Lokale HTTP-server* aan, poort 8765, sleutel van minstens 8 tekens. Voorbeeld:

```sh
curl -H "X-Bridge-Key: JOUWSLEUTEL" http://TABLET-IP:8765/on
curl -H "X-Bridge-Key: JOUWSLEUTEL" "http://TABLET-IP:8765/set?brightness=60&mode=warm&effect=vast"
curl -H "X-Bridge-Key: JOUWSLEUTEL" http://TABLET-IP:8765/state
```

Paden: `/on`, `/off`, `/state`, `/set?brightness=10..100&mode=warm|multi&effect=vast|knipperen|strobo|puls|afwisselend|twinkelen&state=on|off`.
Geef de tablet in je router een vast IP-adres als je dit gebruikt.
