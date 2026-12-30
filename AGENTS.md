# Du kör för fort – projektregler

Reglerna i `E:\AI\programmering\AGENTS.md` gäller även här. Den här filen antecknar godkända planändringar.

## Godkänt 2026-12-29: varning för fartkameror

Godkänt med knappen "GODKÄNN PLANÄNDRING" under det fullt utskrivna förslaget.

1. **Varningen**
   - Ungefär 500 meter före en kamera visas en kamerasymbol vid hastighetsskylten, även ovanpå andra appar och på låsskärmen.
   - Mobilen vibrerar kort och ett eget dubbelpip hörs en gång, även om man håller farten. Under samtal bara i samtalet.
   - Symbolen försvinner när kameran är passerad. Fortkörningslarmet är oförändrat.
2. **Inställningen "Fartkameror"**
   - Av från början.
   - När den är på går det inte att stänga av pip och vibration eller välja tyst läge (appen ska inte bli en ren kameravarnare).
3. **Datan**
   - Listan hämtas från Trafikverket varje vecka i samma jobb som hastighetsdatan och sparas i mobilen.
   - Positionen lämnar aldrig telefonen.
4. **Filer:** nytt skript i `verktyg/`, `hastighetsdata.yml`, ny fil i appen för kamerorna samt ändringar i `DataManager.kt`,
   `SpeedTracker.kt`, `Warner.kt`, `MainActivity.kt`, `Signs.kt`, `SignOverlay.kt` och `WakeScreen.kt`.
5. **Ingår inte:** polisens mobila kontroller, röstklipp om kameror och Google Play. Push frågas om separat.
6. **Ändrades utöver fillistan** (behövdes för punkterna ovan): `SpeedService.kt` (symbolen ovanpå andra appar), `Beeper.kt` och
   `Preview.kt` (dubbelpipet och provlyssningen), testerna i `CamerasTest.kt`. `lastkajen-lista.yml` användes en gång för att
   läsa kameralistan och är återställd.
