# Testplan met de echte lampjes

Houd tijdens het testen het scherm **Diagnose** open (TX = verzonden, RX = ontvangen, ASCII en hex)
en noteer per stap wat je ziet. Bij problemen: *Diagnose › Delen* en stuur het log mee.

Voorbereiding: officiële app en telefoon-Bluetooth uit, tablet binnen ~5 m van het kastje.

| # | Test | Hoe | Verwacht |
| - | ---- | --- | -------- |
| 1 | Eerste verbinding | Dienst starten | Log: `Scannen…`, `Lampjes gevonden en opgeslagen`, `Verbonden met …`, `TX 00TM1…` → `RX 00AK`. Melding: *iSparkle verbonden*. |
| 2 | Aan | Knop **Aan** (of HA) | `TX 01PW1`, `02PT1111000010000`, `03PT0000000000000`, elk gevolgd door `NNAK`. Lampjes warm wit 100 %. HA-entiteit **pas na de laatste AK** op aan. |
| 3 | Uit | Knop **Uit** | `TX NNPW0` → `NNAK`. Lampjes uit. **Belangrijkste test:** werkt `PW0` niet? Ga naar stap 3b. |
| 3b | Uit-varianten | *Diagnose*: probeer *GOK: uit als frame met niveau 00*, of een eigen commando | Noteer welke de lampjes echt uit zet. Zet die in *Instellingen › Uit-commando* (meerdere scheiden met `;`). |
| 4 | Helderheid | Schuif 10 % … 100 % en in HA 1 %, 50 %, 100 % | Frames `PT111LL000LL000`; zichtbaar verschil. HA toont 10 %-stappen. |
| 5 | Kleur | Kleur → Meerkleurig, terug naar Warm wit (app en `select.kerstboom_kleur`) | Frame begint met `PT10` resp. `PT11`. |
| 6 | Effecten | Vast, Knipperen, Strobo, Puls, Afwisselend, Twinkelen | Noteer of elk effect er goed uitziet. |
| 7 | Volgnummer | 10× snel achter elkaar aan/uit in HA | Volgnummers lopen door (…, 07, 08, …) zonder terug naar 00; geen time-outs; de eindtoestand klopt met HA. |
| 8 | Stilte 30 min | 30 min niets doen (heartbeat standaard elke 5 min een klok-commando) | Log: elke 5 min `Heartbeat: klok` met AK. Verbreekt het kastje zelf de verbinding? Dan zie je `Verbinding verbroken` gevolgd door herverbinden binnen ~1 s en de toestand opnieuw. Noteer hoe vaak dat gebeurt. |
| 9 | Bezet | Officiële app op de telefoon openen en verbinden | Tablet: status *Niet gevonden / Kan niet verbinden – mogelijk bezet door ander apparaat*, poging elke 1–30 s. Telefoon-app sluiten → tablet verbindt vanzelf en zet de toestand terug. |
| 10 | Buiten bereik | Tablet ver weg of Bluetooth uit en weer aan | Status *Bluetooth staat uit* / *Niet gevonden*; na terugkomst automatisch verbonden. |
| 11 | Stroom eraf | Stekker van de lampjes eruit, 10 s wachten, er weer in | Lampjes beginnen te knipperen (fabrieksmodus). Binnen ~5–40 s: herverbinden en de gewenste toestand opnieuw → lampjes weer zoals in HA. |
| 12 | Tablet herstarten | Zie INSTALLATIE §5 | Dienst start vanzelf, verbindt, en zet de laatste toestand terug. |
| 13 | MQTT-broker weg | Mosquitto add-on even stoppen | App crasht niet, MQTT-status *Niet verbonden – opnieuw over …*; HA toont *niet beschikbaar* (Last Will). Broker weer aan → binnen 60 s verbonden, entiteiten weer beschikbaar. |
| 14 | HA herstarten | HA herstarten | Entiteiten komen terug (discovery opnieuw op `homeassistant/status = online`), automatisering synchroniseert de boom na ~60 s. |
| 15 | Automatisering | Woonkamer + keuken aan → na ~10 s boom aan. Eettafel aan, keuken uit → niets. Alles uit → na ~10 s boom uit. | Zoals beschreven, geen geflapper. |
| 16 | Klok | Knop *Klok synchroniseren* | `TM1jjjjmmdduummss` met de tijd van de tablet, gevolgd door AK. |

## Wat te noteren en terug te koppelen
- Werkt `PW0` als uit? (Stap 3)
- Verbreekt het kastje zelf de verbinding na een tijd stilte, en na hoeveel minuten? (Stap 8)
- Geeft het opnieuw sturen van de toestand na een herverbinding een zichtbare hapering? Zo ja, en is
  er geen stroomonderbreking geweest, dan kun je *Toestand opnieuw sturen na elke herverbinding* uitzetten
  (maar dan herstelt de app de toestand na stroomuitval niet meer vanzelf).
- Staan er nog timers van de officiële app op het kastje (lampjes gaan op vaste tijden zelf aan of
  uit)? Wis ze in *Diagnose* met *Timer slot 1/2 wissen*; Home Assistant regelt het schema.
