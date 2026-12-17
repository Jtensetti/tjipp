# Tjipp – kontroll på plats

Läsaren körs på en bemannad, betrodd dator. Den verifierar utfärdarens signatur;
kontrollanten jämför själv bilden med personen.

## Starta

Node 24 på Linux eller macOS. Konfigurationen är en privat JSON-fil (0600):

| Fält | Innehåll |
| --- | --- |
| `issuer` | Utfärdarens HTTPS-ursprung, t.ex. `https://issuer.example` |
| `audience` | Läsarens id enligt utfärdarens `readers` |
| `secret` | Läsarens hemlighet, minst 32 slumpbyte base64url |
| `publicKey` | Utfärdarens publika Ed25519-nyckel, SPKI DER base64. Verifiera den via separat kanal |
| `jp2Python` | Valfritt: Python 3.12 för att visa JPEG 2000 (se nedan) |

```sh
node reader.mjs /privat/lasare.json
```

Öppna startlänken i ett privat fönster på samma dator. Länken gäller tills
processen stängs med Ctrl+C.

## Gör en kontroll

1. Skanna en ny QR-kod från besökarens Tjipp (kamera eller extern läsare + Retur).
2. Jämför de sex siffrorna på båda skärmarna. Avbryt vid avvikelse.
3. Jämför den verifierade bilden på din skärm med personen. Avbryt vid tvekan.
4. Välj **Stäng och rensa**. Spara inga skärmbilder. Bilden försvinner efter 30 s.

En bild på besökarens telefon räcker aldrig.

## JPEG 2000

Utelämna `jp2Python` om webbläsaren visar JPEG 2000 själv. Annars avkodar en
isolerad process (Landlock ABI 3 och seccomp, högst åtta sekunder) originalet
till en tillfällig PNG efter att signaturen har verifierats. Kontrollera miljön först:

```sh
REQUIRE_JP2_WORKER=1 /opt/tjipp/venv/bin/python3 -B -m unittest -v test_render.py
```

## Prov

```sh
node --test test.mjs
```

Läsaren lyssnar bara på `127.0.0.1`, skickar en ny nonce per avläsning och
verifierar signaturen över bild, utfärdare, mottagare, möte, nonce, kod,
giltighet och bilddatum innan något visas. Den lagrar ingenting.
