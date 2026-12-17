# Tjipp – kontroll på plats

Privat pilot för en bemannad, betrodd dator. Använd syntetiska testuppgifter.
Läsaren verifierar utfärdarens signatur. Den som gör kontrollen måste själv
jämföra bilden med personen framför sig.

## Starta läsaren

Använd Node 24 på Linux eller macOS. Förvara en privat JSON-fil med behörighet
`0600` utanför Git. Fälten ska innehålla strängar.

| Fält | Innehåll |
| --- | --- |
| `issuer` | Utfärdarens fasta HTTPS-ursprung utan avslutande snedstreck, exempelvis `https://issuer.example` |
| `audience` | Den egna läsarens unika id enligt utfärdarens `readers` |
| `secret` | Samma läsares hemlighet, minst 32 slumpbyte kodade som base64url utan utfyllnad |
| `publicKey` | Den publika nyckeln till utfärdarens `signer`, Ed25519 i DER-formatet SubjectPublicKeyInfo, kodad som vanlig base64 |
| `jp2Python` | Valfritt på Linux x86-64. Absolut sökväg till en betrodd Python 3.12 i läsarens lokala miljö, exempelvis `/opt/tjipp/venv/bin/python3` |

Verifiera nyckeln med utfärdaren via en separat betrodd kanal. Kopiera aldrig
utfärdarens privata nyckel till läsaren. Synkronisera systemklockorna.

```sh
node reader.mjs /privat/lasare.json
```

Öppna hela startlänken från terminalen i ett privat webbläsarfönster på samma
dator. Länken ger tillgång till läsaren tills processen stängs. Håll terminalen
privat och undvik att logga dess utdata. Använd en flik och en kontroll åt gången.
Avsluta med Ctrl+C när arbetspasset är slut.

## Gör en kontroll

1. Be besökaren vända kortet i Tjipp. Läs av en ny QR-kod med kameran eller
   en extern läsare som skriver koden i fältet och avslutar med Retur.
2. Jämför de sex siffrorna på båda skärmarna. Besökaren ska kontrollera
   mottagarens namn innan hen godkänner delningen. Vid avvikelse ska båda avbryta.
3. Vänta på verifierad signatur och bild på din egen skärm. Jämför bilden med
   personen. Vid tvekan eller utebliven bild ska du avbryta och be om annan legitimation.
4. Välj **Stäng och rensa** direkt. Spara inga skärmbilder. Uppgifterna döljs
   också när sidan lämnas eller tiden går ut. En påbörjad överföring kan redan
   ha nått datorn när du stänger vyn.

Kameraläsning kräver webbläsarstöd för `BarcodeDetector` och QR. Om avkodning
misslyckas avbryts kontrollen.
Textuppgifter ensamma eller en bild på besökarens telefon räcker aldrig.

## Visa JPEG 2000

Utelämna `jp2Python` om webbläsaren själv kan visa JPEG 2000. För andra
webbläsare kan läsaren skapa en tillfällig PNG på den lokala datorn. Läsaren
verifierar signaturen över originalet före avkodning. Den skickar enbart
bilden till en separat process som bevarar avkodade färgpixlar och mått.
PNG-bilden används endast för visning. Den signerade handlingen ändras aldrig.

Detta läge kräver Python 3.12 med NumPy och OpenCV enligt
[`requirements.lock`](../requirements.lock), källträdet under `verification/`
och en Linuxvärd med Landlock ABI 3 eller senare samt seccomp. Skydda
programfiler och Pythonmiljö mot ändringar. Kör nedanstående kontroll i denna
katalog med samma Python som i konfigurationen före användning.

```sh
REQUIRE_JP2_WORKER=1 /opt/tjipp/venv/bin/python3 -B -m unittest -v test_render.py
```

Isoleringen aktiveras innan processen läser bilden. Om isolering eller
avkodning misslyckas, om bilden överskrider storleksgränserna eller om
processen tar mer än åtta sekunder avbryts visningen. Ingen ny avkodning
görs utan isolering. Kontrollera också en syntetisk JPEG 2000 i läsarens
webbläsare. Ett separat test av pixelomvandlingen räcker inte för driftsättning.

## Prova med syntetiska data

Kör `node --test test.mjs` i denna katalog. Testerna använder tillfälliga
nycklar, en simulerad utfärdare, bildmarkörer och en lokal HTTP-server.
För ett prov med lokal HTTPS-utfärdare ska dess certifikat täcka värdnamnet i
`issuer`. Använd vid behov `NODE_EXTRA_CA_CERTS=/privat/test-ca.pem node reader.mjs /privat/lasare.json`.
Anslut en separat testklient med syntetisk, signerad bild från samma utfärdare.
Prova först avslag. Läs därefter av en ny kod, godkänn och kontrollera att
bilden försvinner inom 30 sekunder. Prova att den använda koden nekas och
att en annan publik nyckel i läsaren aldrig ger en bild.

Läsaren lyssnar på en tillfällig port på `127.0.0.1`. Webbläsaren får varken
mottagarens hemlighet eller rätt att välja utfärdare. Den lokala processen
skickar en ny slumpmässig nonce med varje avläsning och verifierar signaturen
över mottagna byte, utfärdare, mottagare, möte, nonce, kontrollkod, giltighet
och bilddatum innan den lämnar ut namn och bild till vyn. Läsaren har ingen
beständig lagring. Pilotprovet täcker inte skydd mot en komprometterad dator,
skärminspelning eller vidaresändning av en pågående kontroll.
