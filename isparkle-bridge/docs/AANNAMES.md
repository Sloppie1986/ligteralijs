# Aannames en wat niet getest kon worden

De app is gebouwd en de protocollogica is met **44 unit tests** (nep-transport) gecontroleerd.
Bluetooth met de echte lampjes, de tablet zelf en jouw MQTT-broker kon ik in mijn omgeving **niet**
testen. Hieronder staat wat daardoor onzeker is, met de plek waar je het test.

## Niet getest (geen hardware)
| Onderdeel | Risico | Test |
| --- | --- | --- |
| Alle Bluetooth-communicatie met het NS-BT-LED-kastje | Hoog: alles hangt hiervan af | Testplan 1–7 |
| Verbinden op opgeslagen adres zonder te scannen | Als het kastje een wisselend (random) adres gebruikt, faalt dit steeds na 15 s; de app scant dan alsnog (trager, maar werkt) | Log: zie je steeds `Direct verbinden mislukt`? Meld het. |
| Scannen met scherm uit | Android levert met scherm uit alleen gefilterde scanresultaten; de app filtert dan op exacte naam `iSparkle` en het opgeslagen adres | Testplan 11 met screensaver/scherm uit |
| Gedrag op Android 14–16 van de Pixel Tablet (voorgronddienst, opstarten na herstart, Fully ernaast) | Middel | Testplan 12, INSTALLATIE §5 |
| MQTT-discovery in jouw HA-versie | Laag: standaard JSON-schema-light, select, sensor (enum), button | INSTALLATIE §3 |
| HA-automatisering | entity_id's niet geverifieerd (ik zie alleen namen; "Woonkamer" bestaat twee keer) | Testplan 15 |
| Unit tests op Android zelf / emulator | Er is geen emulator gebruikt; alleen gebouwd + Android Lint (0 fouten) | – |

## Uit de referentiebron gehaald (geverifieerd in de broncode, niet op jouw lampjes)
- UUID's, schrijven zonder antwoord, notificaties op RX, filter op naam zonder service-UUID.
- Frame-indeling `PT` + kleur + fade + a(2) + t(3) + b(2) + u(3); afronden/begrenzen 0–999.
- Effecten (snelheid 1): Vast = a=b=niveau, t=u=0. Knipperen = (niveau, **12**, 0, **12**), dus 12 ticks aan
  en 12 uit (niet "0 uit" zoals in de opdrachtsamenvatting). Strobo = (niveau, 4, 0, 8). Puls = fade-frame
  (0, 50, 0, 50): **helderheid telt bij puls niet mee**. Afwisselend en Twinkelen staan ook in de bron en zijn meegenomen.
- **Uit = `PW0`.** De referentie-app gebruikt `PW0` als uit-commando (App.tsx en programs.ts), en voor
  aan stuurt hij de volledige lichtreeks (`PW1` … `PT0000000000000`). Dat is dus geen gok meer, maar
  wel ongetest op jouw lampjes. Het blijft instelbaar.
- Volgnummer 00–99, loopt door op dezelfde verbinding (ook 99 → 00), begint op 00 bij een nieuwe verbinding.
- Antwoord: precies `NNAK` = goed; begint met `NN` maar is geen AK = afgewezen; anders negeren. Time-out 5 s.
- Time-outs: verbinden 15 s, services 8 s, notificaties 8 s, verbreken 4 s, scannen 8 s.
- Klok `TM1jjjjmmdduummss`; timers `SP1/SP3 + HHMMHHMM`, wissen `SP200000000` / `SP400000000`.

## Eigen aannames / keuzes (instelbaar waar mogelijk)
| Aanname | Waarom | Instelbaar |
| --- | --- | --- |
| Na elke (her)verbinding eerst klok (`TM1`) en dan de gewenste toestand opnieuw sturen | Herstel na stroomuitval; gevraagd in de opdracht | Ja, beide schakelaars |
| Heartbeat elke 5 min met het klok-commando | Onbekend of het kastje een keep-alive nodig heeft; `TM1` is onschadelijk | Ja: interval (0 = uit) en soort (klok of toestand) |
| Na 3 afwijzingen van dezelfde toestand niet meer automatisch opnieuw sturen | Voorkomt een eindeloze lus bij een verkeerd uit-commando | Nee; een nieuw commando probeert het weer |
| Diagnose-commando's die mislukken leiden ook tot opnieuw verbinden | Na een fout is de toestand van het volgnummer onzeker (opdracht: altijd herverbinden) | Nee |
| Kleur via aparte `select`-entiteit, effecten via de effectlijst van de lamp | Netter dan combinaties in één effectlijst | – |
| HA-helderheid 0–255 wordt afgerond naar 10 %-stappen (1–255 → 10–100 %) | Kastje kent alleen niveaus 1–10 | – |
| Bij een nieuw commando wordt een lopende backoff na 3 s onderbroken | Snelle reactie op HA zonder Android's scanlimiet (5 scans/30 s) te raken | – |
| Eerste gevonden "iSparkle" wordt onthouden; andere iSparkles in de buurt worden alleen gelogd | Eén set lampjes; buren met dezelfde lampjes zijn onwaarschijnlijk | *Lampjes vergeten* |
| Permanente partial wake lock | Tablet staat aan de lader | Nee |
| `EncryptedSharedPreferences` (androidx security-crypto 1.1.0) | Gevraagd; Google heeft deze bibliotheek als verouderd gemarkeerd maar hij werkt. Als de sleutel onleesbaar wordt (bijv. na herstel), worden alleen wachtwoord/sleutel gewist en meldt het log dat | – |

## Bekende beperkingen
- Timers op het kastje (SP) zitten alleen in Diagnose (wissen), niet in de bediening: Home Assistant doet het schema.
- Geen effectsnelheid-instelling (altijd snelheid 1).
- Geen TLS-certificaatcontrole-opties voor MQTT anders dan het standaard Android-vertrouwen.
