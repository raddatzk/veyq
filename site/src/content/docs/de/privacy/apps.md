---
title: "Datenschutz in den veyq-Apps"
description: Die Datenschutzerklärung der veyq-Apps — wer verantwortlich ist, womit die App sich verbindet, was auf deinem Gerät bleibt und welche Rechte du hast.
sources:
  - docs/crosscutting/native-apps.md
  - docs/decisions/0143-the-apps-draw-a-memorys-places-and-maps-mapkit-on-apple-the-cores-raster-map-elsewhere-one-consent-per-device.md
  - docs/decisions/0164-the-phone-and-mac-apps-ship-as-a-signed-apk-and-dmg-on-the-release-and-through-the-stores-where-a-platform-has-no-other-way.md
---

Stand: 27. Dezember 2026

Diese Erklärung gilt für die veyq-Apps auf iPhone, iPad, Mac, Apple TV, Android, Linux und Windows.

**Kurz gesagt:** Die App spricht mit dem veyq-Server, den du auswählst. Ich, der Anbieter der App, bekomme davon
nichts. In der App stecken keine Werbung, kein Tracking und keine Nutzungsstatistik.

## Wer verantwortlich ist

**Für die App** ist verantwortlich:

Kevin Raddatz  
E-Mail: veyq@raddatz.me

**Für deinen Server** ist verantwortlich, wer ihn betreibt. Das ist meist jemand anderes: deine Familie, dein Verein
oder du selbst. Dein Konto und alles, was du in veyq aufbewahrst, liegt dort und nicht bei mir. Was dieser Server
verarbeitet, warum und wie lange, steht in seiner eigenen Datenschutzerklärung. Du findest sie auf deinem Server unter
`/privacy`.

## Was die App an deinen Server schickt

Die App überträgt, was du tust: Sie meldet dich an, lädt Inhalte hoch und holt sie ab. Fotos, Dateien, Namen und
Notizen verschlüsselt sie vorher auf deinem Gerät, der Server kann sie nicht lesen ([Sind meine Daten
sicher?](/de/privacy/is-my-data-safe/)). Lesen kann er, was er für den Betrieb braucht, etwa deine E-Mail-Adresse, die
Größe einer Datei und den Zeitpunkt des Hochladens. Wie bei jeder Verbindung sieht er auch deine IP-Adresse.

Verschlüsselte Inhalte können in einem Speicher außerhalb des Servers liegen. Dann lädt die App sie direkt von dort,
und dieser Anbieter sieht deine IP-Adresse. Wer das ist, sagt die Datenschutzerklärung deines Servers.

Öffnest du einen Link, den dir jemand geschickt hat, verbindet sich die App mit dem Server, von dem er stammt.

## Welche anderen Dienste die App anfragt

Einige Funktionen brauchen einen Dienst außerhalb deines Servers. Welcher das ist, legt fest, wer deinen Server
betreibt, und kann ihn auch abschalten. Jeder dieser Dienste sieht deine IP-Adresse, und bis auf Apple Karten erfährt
er mit der Anfrage meist auch die Adresse deines Servers.

- **Karten.** Erst wenn du die Kartendienste einschaltest. Auf iPhone, iPad und Mac kommt die Karte von Apple (Apple
  Karten), sonst von dem Kartendienst, den dein Server nutzt. Der Dienst sieht, welchen Ausschnitt du anschaust. Du
  kannst die Karten jederzeit wieder ausschalten.
- **Ortsnamen.** Ebenfalls erst mit den Kartendiensten. Der Dienst bekommt die Koordinaten des Orts, dessen Name
  gesucht wird.
- **Prüfung auf geleakte Passwörter.** Wenn du ein neues Passwort wählst. Der Dienst bekommt die ersten fünf Zeichen
  des SHA-1-Hashes, nicht das Passwort.
- **Wechselkurse.** Wenn ein Eintrag in einer Kasse eine andere Währung hat, höchstens einmal am Tag. Die Anfrage
  nennt nur das Datum.

Rechtsgrundlage ist bei Karten und Ortsnamen deine Einwilligung (Art. 6 Abs. 1 lit. a DSGVO), bei den beiden anderen
das berechtigte Interesse, dein Konto zu schützen und dir das Nachschlagen zu ersparen (Art. 6 Abs. 1 lit. f DSGVO).

## Was auf deinem Gerät bleibt

- **Deine Anmeldung.** Bleibst du angemeldet, liegen die Schlüssel dafür im geschützten Speicher deines Geräts, auf
  Apple-Geräten im Schlüsselbund. Face ID, Touch ID oder Fingerabdruck prüft dein Gerät selbst. Die App erfährt nur,
  ob es geklappt hat.
- **Inhalte für unterwegs.** Was du ansiehst oder offline verfügbar machst, speichert die App verschlüsselt. Wie viel
  Platz das belegen darf, stellst du ein ([Inhalte offline nutzen](/de/getting-started/use-content-offline/)).
- **Einstellungen,** zum Beispiel Sprache, Darstellung und deine Zustimmung zu den Karten.
- **Dateien, die du über das Teilen-Menü schickst.** Auf iPhone und iPad liegen sie unverschlüsselt im Speicher der
  App, bis sie hochgeladen sind. Danach löscht die App sie.

Meldest du dich ab, löscht die App deine Anmeldung und die Inhalte für unterwegs von diesem Gerät.

## Welche Berechtigungen die App braucht

- **Kamera:** um QR-Codes zu lesen, etwa auf deinem Notfall-Kit oder von einem anderen Gerät. Das Bild bleibt auf dem
  Gerät.
- **Fotos:** auf Apple-Geräten nur, um ein Bild in deinen Fotos zu sichern. Auf Android auch, um Fotos und Videos mit
  Aufnahmeort hochzuladen, wenn du das erlaubst.
- **Lokales Netzwerk:** um einen Server bei dir zu Hause zu erreichen.
- **Mitteilungen (Android):** um den Fortschritt beim Hoch- und Herunterladen und die Musiksteuerung zu zeigen.

Die App funktioniert auch, wenn du etwas davon ablehnst, nur die jeweilige Funktion nicht.

## App Store, Google Play und Testversionen

Lädst du die App aus einem Store, verarbeitet dessen Anbieter deine Daten in eigener Verantwortung:
[Apple](https://www.apple.com/legal/privacy/) oder [Google](https://policies.google.com/privacy). Hast du in deinem
Gerät erlaubt, dass Absturzberichte an App-Anbieter gehen, bekomme ich diese Berichte. Sie enthalten technische
Angaben wie Gerätemodell, Systemversion und die Stelle im Programm, aber nicht deinen Namen. Ich nutze sie nur, um
Fehler zu beheben. Auf Apple-Geräten widerrufst du die Zustimmung unter **Einstellungen → Datenschutz & Sicherheit →
Analyse & Verbesserungen**.

Testest du die App über TestFlight, bekomme ich zusätzlich deinen Namen und deine E-Mail-Adresse, wenn ich dich damit
eingeladen habe, außerdem, wie oft du die App startest, und die Rückmeldungen, die du abschickst.

Rechtsgrundlage ist das berechtigte Interesse an einer App, die funktioniert (Art. 6 Abs. 1 lit. f DSGVO), beim Testen
deine Einwilligung (Art. 6 Abs. 1 lit. a DSGVO). Was ich davon selbst
speichere, lösche ich, sobald der Fehler behoben ist, spätestens nach 90 Tagen.

## Wenn du mir schreibst

Dann verarbeite ich deine Nachricht und deine Adresse, um dir zu antworten (Art. 6 Abs. 1 lit. f DSGVO).
Ich lösche beides, wenn die Sache erledigt ist, spätestens nach einem Jahr.

## Dein Konto löschen

Das geht in der App unter Einstellungen. Gelöscht wird es auf deinem Server. Was dort danach noch wie lange bleibt,
steht in dessen Datenschutzerklärung.

## Deine Rechte

Du kannst Auskunft verlangen, was über dich gespeichert ist, und es berichtigen, löschen, einschränken oder dir
herausgeben lassen (Art. 15 bis 20 DSGVO). Eine Einwilligung kannst du jederzeit für die Zukunft widerrufen. Geht es
um dein Konto oder deine Inhalte, wende dich an die Person, die deinen Server betreibt, denn ich habe darauf keinen
Zugriff. Geht es um die App, schreib mir.

**Widerspruch:** Wo sich diese Erklärung auf ein berechtigtes Interesse beruft (Art. 6 Abs. 1 lit. f DSGVO), kannst du
aus Gründen, die sich aus deiner besonderen Situation ergeben, jederzeit widersprechen (Art. 21 DSGVO).

Du kannst dich auch bei einer Datenschutz-Aufsichtsbehörde beschweren, zum Beispiel bei der an deinem Wohnort.

## Änderungen

Ändert sich die App, passe ich diese Seite an. Das Datum oben sagt, von wann sie ist.
