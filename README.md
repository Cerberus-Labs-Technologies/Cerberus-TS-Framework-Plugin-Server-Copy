# Cerberus TS · Server Copy

Ein Cerberus-Plugin von **Cerberus Labs**. Ein eigener normaler TeamSpeak-Client verbindet sich mit einer Quelle, liest die für ihn sichtbare Serverstruktur und speichert eine Vorlage. Im Framework-Webinterface kann diese Vorlage auf dem Hauptserver angelegt werden.

## Installation

1. Framework auf Commit [`fce2aa4`](https://github.com/Cerberus-Labs-Technologies/Cerberus-TS-Framework/commit/fce2aa4) oder neuer aktualisieren. API-Snapshot: [`2.0.0-fce2aa4`](https://github.com/Cerberus-Labs-Technologies/Cerberus-TS-Framework/releases/tag/api-2.0.0-fce2aa4). Dieses Plugin benötigt die neue `VoiceConnection.readServerStructure()`-API. Ein älterer Framework-Container muss aktualisiert werden.
2. Das fertige [Release-JAR](https://github.com/Cerberus-Labs-Technologies/Cerberus-TS-Framework-Plugin-Server-Copy/releases/download/v1.0.2/server-copy-1.0.2.jar) herunterladen. Alternativ mit JDK 21 `./gradlew build verifyIdeSources` ausführen oder das JAR aus dem GitHub-Actions-Artefakt `plugin-Linux` verwenden.
3. `build/libs/server-copy-1.0.2.jar` im Framework unter **Plugins → JAR hinzufügen → Aktivieren** laden. Ein Neustart des Frameworks ist dafür nicht nötig.
4. **Server Copy** öffnen. Schreibaktionen benötigen ein Web-Admin-Konto; Musik- und Lesekonten können keine Aufnahme oder Übertragung starten. Konsolen-/Chatstatus: `servercopy status` und `servercopy list`, im Chat mit `!`; Recht `servercopy.admin`.

## Aufnahme

Host und **Voice-/UDP-Port** der Quelle, optionales Serverpasswort, Clientname und Vorlagenname eingeben. Auf **Verbinden & Vorlage speichern** klicken. Die Quelle benötigt keinen Query-Zugang. Der Bot nutzt die TS3J-Clientverbindung mit dem TS6-kompatiblen Handshake des Frameworks. Der UDP-Zugriff zum Ziel muss vom Container aus möglich sein. Hostnamen werden direkt aufgelöst; für SRV-Aliase den tatsächlichen Host/Port eintragen.

Während der Aufnahme ist der Client auf der Quelle sichtbar. Er liest die beim Beitritt gelieferte Channel-Liste, fragt Informationen/Beschreibungen, Server-/Channelgruppen und lesbare Gruppenrechte ab und trennt sich anschließend. Er wechselt dafür nicht durch die Channels. Die Identität wird pro Host/Port wiederverwendet (`identities/*.ini`, nur für den Containerbenutzer lesbar). So kann der Betreiber der Quelle diesem Client bei Bedarf Leserechte erteilen und die Aufnahme wiederholen. Das eingegebene Serverpasswort wird nicht gespeichert.

Übertragen werden Namen, Hierarchie, Vorgänger-Reihenfolge, Thema, lesbare Beschreibung, Codec, Qualität, Kapazitäts-/Talkpower-Einstellungen sowie normale Server- und Channelgruppen mit lesbaren Rechten und Gruppensortierung. Rechte werden nach **Berechtigungsnamen** übertragen; numerische Permission-IDs können zwischen Serverversionen abweichen.

Nicht lesbare Daten werden mit Hinweisen kenntlich gemacht. Ein gewöhnlicher Gast darf insbesondere Gruppenrechte oft nicht auflisten. Verborgene Passwörter, Icons, Dateien, Benutzerzuweisungen, individuelle Channel-/Clientrechte, Bans und der Servername werden nicht kopiert. Ein passwortgeschützter Quell-Channel wird ohne Passwort angelegt und im Ergebnis ausdrücklich genannt; das Passwort muss anschließend im Ziel gesetzt werden. Beschreibungen werden unverändert gespeichert, können also weiter auf Ressourcen der Quelle verweisen.

## Gespeicherte Vorlagen & Import

- Vorlagen liegen persistent unter `data/plugins/server-copy/snapshots/<id>.yml` (tatsächlicher Datenpfad laut Framework-Konfiguration). Bis zu 50 Vorlagen, maximal 512 Channels, 128 Gruppen je Typ und 1 MiB pro Vorlage. Die angezeigte Reihenfolge wird aus `channel_order` als Vorgänger-ID aufgebaut, nicht anhand numerischer Channel-IDs.
- Vorlage auswählen: Channelbaum, Themen, Beschreibungen als sicherer Klartext, Gruppen, Anzahl lesbarer Rechte und Einschränkungen prüfen. JSON-Download sichert dieselben Daten. Die YAML-Dateien können bei ausgeschaltetem Plugin gesichert und zurückkopiert werden.
- Zielnamen (max. 25 Zeichen), optionalen Parent-Channel (`0` = Hauptebene) und Übernahme lesbarer Gruppenrechte wählen. **Import prüfen** verändert den Hauptserver nicht. Gleiche Ziel-Channel-/Gruppennamen und unvollständige oder widersprüchliche Hierarchien werden vorab abgelehnt.
- Angelegt wird ein **neuer Bereich** mit permanenten Channels. Alle Parent- und Vorgänger-IDs werden auf die neuen IDs abgebildet. Der tatsächliche Default-Channel bleibt erhalten. Gruppen heißen beispielsweise `Kopie · Member`; die maximal 30 Zeichen langen Gruppennamen werden vorab auf Kollisionen geprüft. Gruppen werden niemandem automatisch zugewiesen.
- Nach Prüfung den Zielnamen als Bestätigung eingeben und **Kopie jetzt anlegen** wählen. Bestehende Channels/Gruppen werden weder überschrieben noch gelöscht.
- Jede erzeugte Objekt-ID wird unter `imports/*.yml` protokolliert. Bei Rechtefehlern kann ein Teilimport bestehen bleiben; es gibt keine erzwungene automatische Löschung. Das Protokoll nennt die angelegten Objekte zur manuellen Prüfung. Fehlgeschlagene einzelne Gruppenrechte erscheinen als Warnung. Vor einem erneuten Versuch einen anderen Zielnamen wählen oder den Teilimport bewusst selbst aufräumen.
- **Vorlage löschen** entfernt nur die gespeicherte Vorlage, niemals bereits angelegte Serverobjekte.

## HTTP-API

Alle Routen liegen unter `/api/plugins/server-copy`, mit Framework-Cookie/CSRF oder passenden Bearer-Scopes:

| Methode | Pfad | Zweck |
|---|---|---|
| GET | `/status` | Jobstatus und Vorlagenübersicht |
| POST | `/capture` | `{host,port,password?,nickname?,name}`; startet asynchron |
| GET | `/snapshots/{id}` | Vollständige gespeicherte Vorlage |
| DELETE | `/snapshots/{id}` | Nur Vorlage löschen |
| POST | `/snapshots/{id}/plan` | `{rootName,parentId,copyPermissions}`; Vorschau |
| POST | `/snapshots/{id}/apply` | Wie Vorschau plus `confirmation: rootName`; startet asynchron |

Es läuft jeweils höchstens eine Aufnahme oder Übertragung. Beim Deaktivieren werden Client und Worker beendet. Bereits gespeicherte Vorlagen bleiben erhalten.

## Entwicklung & Protokollabgleich

`./gradlew build verifyIdeSources` baut mit aktivierter SHA-256-Abhängigkeitsprüfung. Für lokale API-Entwicklung kann `-PcerberusApiJar=/absoluter/pfad/zum/framework.jar` verwendet werden; Kotlin und Framework werden nicht ins Plugin-JAR eingebettet.

Der Quellserver wird über das Clientprotokoll gelesen, das Ziel über die bestehende Framework-Query-Verbindung beschrieben. Berücksichtigt sind [TeamSpeaks Channel-Sortierung](https://teamspeakdocs.github.io/ClientSDK/client_html/ar01s22s02s02.html), [Channel-Beschreibungen](https://teamspeakdocs.github.io/PluginAPI/client_html/ar01s22s02.html) und die [TS3J-Clientimplementierung](https://github.com/Manevolent/ts3j/blob/db57d60c989e399626aa16d921390f5033e6cdeb/src/main/java/com/github/manevolent/ts3j/protocol/socket/client/LocalTeamspeakClientSocket.java). Testumfang und Grenzen stehen in [docs/validation.md](docs/validation.md).

### Isolierter Webtest

`tools/CopyIntegration.java` startet das echte Framework mit simuliertem Quellclient und Zielserver. Keine echten Serverdaten oder Zugangsdaten sind nötig. Mit dem Framework-Classpath kompilieren und starten; die Ausgabe `READY metadata=…` nennt eine private Metadatei. Danach `tools/check-integration.mjs <metadata.json>` mit Node und Playwright ausführen (`CERBERUS_PLAYWRIGHT_MODULE` kann auf `@playwright/test/index.mjs` des Frameworks zeigen, `CERBERUS_BROWSER` auf Chromium). Der Test lädt das tatsächliche JAR hoch, nutzt reguläre Cookie-Anmeldung und überprüft das Webinterface. Für jeden vollständigen Durchlauf einen frischen Fixture starten. `stop` beendet ihn. Metadateien enthalten Testzugänge und gehören nicht ins Repository.

### Passwortgeschützte Quellen und Zeitüberschreitungen

Für geschützte Quellserver das normale Server-Passwort im Aufnahmeformular eintragen. Das Framework muss die Passwortkorrektur für TS3J enthalten ([Commit `05e7a67`](https://github.com/Cerberus-Labs-Technologies/Cerberus-TS-Framework/commit/05e7a67)); das Plugin allein kann den Verbindungsaufbau älterer Framework-Versionen nicht korrigieren. Den aktuellen Framework-Container laden und neu starten. Angegeben wird der Voice-UDP-Port, nicht der SSH-/HTTP-Query-Port.

Aufnahmen melden den fehlgeschlagenen Schritt (Verbinden, Auslesen, Prüfen oder Speichern). Ein Timeout beim Abmelden verwirft eine bereits gelesene Vorlage nicht mehr; die Vorlage enthält dann einen Hinweis. Das Importprotokoll betrifft ausschließlich Importe auf den Zielserver.

Seit Framework-Commit [`d7ea49c`](https://github.com/Cerberus-Labs-Technologies/Cerberus-TS-Framework/commit/d7ea49c) werden vorhandene Client-Identitäten vor dem Beitritt auf mindestens Sicherheitsstufe 20 aufgewertet; Schlüssel und UID bleiben erhalten. Client-Leseanfragen respektieren TS3-Flood-Grenzen. Server Copy 1.0.2 zeigt bekannte Ablehnungen (Identität, Passwort, Sperre oder Flood) gezielt an.
