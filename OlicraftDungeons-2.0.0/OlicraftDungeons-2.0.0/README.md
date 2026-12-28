# Olicraft Dungeons 2.0.0

Plugin dla Paper 1.21.11 / Java 21.

## Budowanie
Wymagany JDK 21 i Maven 3.9+:
```bash
mvn clean package
```
JAR: `target/olicraft-dungeons-2.0.0.jar`

## Instalacja i konfiguracja
1. Wgraj JAR do `plugins/` i uruchom serwer.
2. Otwórz `plugins/OlicraftDungeons/config.yml`.
3. Ustaw `settings.instance-world`, `instance-origin-*`, `instance-spacing`, `max-instances`.
4. Ustaw bezpieczny punkt wyjścia `settings.exit-*`.
5. Ustaw portale: patrz na blok i wpisz `/dungeon setportal F` (powtórz dla E, B, A, S, S+).
6. Gracze klikają odpowiedni blok portalu albo wpisują `/dungeon enter F`.

## Komendy
- `/dungeon` - pomoc
- `/dungeon enter <F|E|B|A|S|S+>` - rozpocznij własną instancję
- `/dungeon invite <gracz>` - zaproś do swojej instancji (60 sekund)
- `/dungeon join <właściciel>` lub `/dungeon accept` - dołącz po zaproszeniu
- `/dungeon invade <właściciel>` - inwazja; koszt wejścia + 50%
- `/dungeon leave` - wyjście; właściciel kończy instancję
- `/dungeon setportal <tier>` - ustaw portal (OP)
- `/dungeon reload` - przeładuj konfigurację (OP)
- `/dungeon end` - zakończ własną instancję (OP)

## Ceny startowe
F: 8 żelaza; E: 8 złota; B: 4 diamenty; A: 8 diamentów;
S: 4 szmaragdy + 2 diamenty; S+: 16 diamentów.
Gość inwazji płaci dodatkowe 50% kosztu, zaokrąglone w górę.

## Mechanika
- Instancje są budowane proceduralnie w oddzielnych, rozdzielonych przestrzennie sektorach jednego świata.
- Każda arena ma ściany, podłogę, skrzynie, fale mobów i bossa.
- Skrzynie są zablokowane do śmierci bossa i wtedy losują nagrody z configu.
- Własny loch jest PvE; inwazja włącza PvP pomiędzy członkami instancji.
- Śmierć w lochu powoduje wyrzucenie ekwipunku, zbroi i offhandu.
- Po zakończeniu/śmierci właściciela instancja jest czyszczona.

## Ograniczenia / ważne uwagi
To jest kompletna wersja funkcjonalna w zakresie opisanych mechanik, ale przed produkcyjnym wdrożeniem należy przetestować na kopii serwera.
- Instancje są odseparowane współrzędnymi, nie osobnymi światami. Ustaw `instance-origin` daleko od budowli graczy i zapewnij teren bez kolizji.
- Proceduralne areny są proste i plugin nadpisuje obszar 31x31x7 w każdym slocie, a po zamknięciu czyści ten obszar. Nie umieszczaj tam własnych budowli.
- Portal jest blokiem wskazanym przez admina (np. blok ramy/portalowy), klikanym prawym przyciskiem.
- Nagrody bossów otrzymuje gracz, który zadał ostatni cios; skrzynie zawierają zwykły loot.
- PvP inwazji jest aktywowane tylko dla członków tej samej instancji, jeśli co najmniej jedna ze stron jest najeźdźcą.
- Inwazje są otwarte dla każdego, kto zna nick właściciela; dopłata działa jako koszt wejścia.
- Zalecane: backup świata przed pierwszym uruchomieniem, test na serwerze testowym, ustawienie `keep-inventory` zgodnie z oczekiwaniami (plugin sam obsługuje ekwipunek podczas śmierci w lochu).
