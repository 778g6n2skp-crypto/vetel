# Vétel

Walkie-talkie telefonra: net, térerő és szerver nélkül, Bluetoothon. Android 8+ és iOS 15+.

## Használat
1. Mindenki ugyanazt a frekvenciát és ugyanazt a csoportkódot állítja be. Az első indításhoz nem kell net.
2. Nyomva tartod a gombot, beszélsz, elengeded. A többieknél közben megszólal.
3. Aki kettőtök között van, annak a telefonja továbbadja a hangot, akkor is, ha más csatornán van.

A „frekvencia” csatornaszám: az app Bluetoothon (2,4 GHz) ad, valódi 446 MHz-es rádióval nem kompatibilis.
Vészhelyzetre ne ezt használjátok: a 112 az.

## Telepítés
A GitHubon az Actions fülön a legutóbbi zöld futás alján két letölthető csomag van.

**Android:** csomagold ki, küldd el a `Vetel.apk` fájlt, és nyissátok meg a telefonon.

**iPhone, Windowsról:** csomagold ki a `Vetel.ipa` fájlt, telepítsd a Sideloadlyt, kösd be kábellel az iPhone-t,
húzd be az IPA-t, és lépj be egy Apple-fiókkal. Utána az iPhone-on: Beállítások, Általános, VPN és eszközkezelés,
fiók megbízhatónak jelölése; majd Adatvédelem és biztonság, Fejlesztői mód bekapcsolása. Ingyenes fiókkal 7 naponta újra kell telepíteni.

## Fejlesztőknek
A csomagformátum két helyen van meg: `android/.../core/*.java` és `ios/Sources/Core.swift`. A `tests/vectors.txt` ellenőrzi, hogy egyeznek.
Az `android/app/friends.keystore` nem titkos kulcs, áruházi kiadáshoz sajátot kell készíteni.

## Webapp
A `web/` mappában van: `npm install`, `npm run build`, `npm test`. A kész oldal a `gh-pages` ágon van.
Neten nyilvános MQTT-közvetítőkön megy, a hang végig titkosított. Térerő nélkül közös hotspoton (Túra mód): induláskor, amíg van net, a telefonok maguktól összekapcsolódnak.
Neten a telepített appokkal is hallják egymást, Bluetoothon nem.

### Hangjel (kísérlet)
`web/src/modem.js`: 2-4 kHz-es csipogás (chirp), 2 mp alatt 8 bit: ki és mit üzen. Teszt: `node modem.test.mjs`, `node jel.test.mjs`.
