# ServerStats

Paper-Plugin (Paper 26.3, Java 25), das Vanilla-Statistiken pro Spieler in SQLite (Standard) oder
MySQL/MariaDB speichert.

## Download

Die fertige `ServerStats-<version>.jar` gibt es rechts unter **Releases**.

## Bauen

Voraussetzung: JDK 25 (z. B. Eclipse Temurin 25).

```powershell
.\gradlew.bat build
```

Ergebnis: `build/libs/ServerStats-<version>.jar` (die einzige Datei, die auf den Server muss).
Die Jar wird reproduzierbar gebaut; die GitHub-Actions-Jar ist bytegleich zur lokalen
(Vergleich über die SHA-256 im Actions-Log).

Lokaler Testserver: `.\gradlew.bat runServer` (Paper 26.3 über run-paper, Ordner `run/`).

## Installation

1. Server stoppen.
2. `ServerStats-<version>.jar` in den Ordner `plugins/` legen.
3. Server starten. Beim ersten Start lädt Paper die Bibliotheken (HikariCP, sqlite-jdbc,
   MariaDB/MySQL Connector/J) von Maven Central nach `libraries/` – der Server braucht dafür Internetzugang.
4. Es entstehen `plugins/ServerStats/config.yml`, `messages.yml` und `stats.db`.
5. Einmalig `/stats admin import` ausführen, um alle bisherigen Spieler zu übernehmen.

Voraussetzung: in `spigot.yml` muss `stats.disable-saving: false` stehen (Standard).

Umstieg auf MySQL/MariaDB: `database.type` und Zugangsdaten in `config.yml` setzen, Server neu starten,
einmal `/stats admin import`.

## Befehle

| Befehl | Permission |
|---|---|
| `/stats hilfe [meine\|ranglisten\|admin]` (`help`) – Themen und Befehle zum Anklicken | alle |
| `/stats`, `/stats blöcke [platziert]`, `/stats ansage` | `serverstats.use` (alle) |
| `/stats top [kategorie] [seite]` | `serverstats.top` (alle) |
| `/stats <spieler>` | `serverstats.others` (op) |
| `/stats admin import\|sync\|reload` | `serverstats.admin.*` (op) |

Kategorien: `abgebaut`, `platziert`, `strecke` (`travel`), `elytra`, `mobs`, `kills`, `tode`, `spielzeit`.

## Testcheckliste (Server)

- [ ] Start ohne Fehler/Warnungen von ServerStats im Log; Dateien unter `plugins/ServerStats/` vorhanden.
- [ ] `/help stats` und `/stats` → keine Konflikte mit anderen Plugins; Tab-Completion für
      Unterbefehle, Kategorien, Seiten und Spielernamen.
- [ ] Join → nach ~10 s eine graue Chat-Zeile; nach Bewegung/Abbau und 30 min erneut, ohne Änderung keine.
- [ ] `/stats ansage` schaltet aus/ein, Zustand überlebt Relog.
- [ ] Blöcke abbauen/setzen, `/stats admin sync`, dann `/stats` → Werte stimmen mit `F3`-Statistik-Menü überein.
- [ ] Platzierung, die ein Schutz-Plugin abbricht (z. B. fremdes Grundstück) → zählt trotzdem (Vanilla-Verhalten).
- [ ] Seerose und Froschlaich setzen → zählen als platziert.
- [ ] Quit und Serverstopp → Werte nach Neustart vorhanden (keine Verluste).
- [ ] `/stats admin import` mit alten Dateien (auch vor 1.13) → Fortschritt alle 10 %, Zusammenfassung.
- [ ] Bedrock-Spieler (Floodgate, `.`-Präfix): `/stats .Name` und Tab-Completion funktionieren.
- [ ] Spieler mit `serverstats.hidden` bzw. in `rankings.excluded-players` fehlt in `/stats top`.
- [ ] Tick-Last mit spark messen (`/spark profiler start --thread "Server thread"`, Join mehrerer Spieler,
      `/stats admin sync`): kein Ausreißer über das Tick-Budget (`sync.tick-budget-ms`).
- [ ] `/stats admin reload` nach Änderung an `messages.yml` → neue Texte aktiv.
- [ ] Update von 1.0.0/1.0.1: alte `messages.yml` wird als `messages-v1.yml.bak` bzw. `messages-v2.yml.bak` gesichert und ersetzt (Log-Meldung).

## Bekannte Einschränkungen

- Spieler namens `top`, `admin`, `ansage`, `hilfe`, `help`, `blöcke`/`bloecke` sind per `/stats <name>` nicht erreichbar.
- Werte sind bis zu `sync.interval-minutes` (Std. 5 min) alt.
- „Platziert“ ist eine Näherung über `minecraft:used` (auch Essen von Karotte/Kartoffel/Beeren zählt mit;
  per `placed.exclude-items` ausschließbar; abgebrochene Platzierungen zählen ebenfalls).
- `serverstats.hidden` wird nur beim Online-Abgleich geprüft; beim Import gilt nur `rankings.excluded-players`.
- Die periodische Synchronisation schreibt nur geänderte Zeilen; `last_sync` bleibt bei unveränderten
  Werten stehen (ein Import liest solche Dateien ggf. erneut ein – Ergebnis identisch).
- Änderungen am Abschnitt `database` greifen erst nach Neustart.
