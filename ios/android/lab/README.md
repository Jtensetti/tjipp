# Tjipp Labb för Android

Den här testappen har ett eget paketnamn, `se.folkidentitet.tjipp.lab`.
Den kan bara registrera för granskning i en separat privat testmiljö.
Använd testhandlingar och syntetiska identiteter. Den vanliga
[Androiddemon](../README.md) är fortfarande ett eget bygge utan nätverk.

## Bygg och testa

Kör i `android/lab` med Java 17, Gradle 8.11.1 och Android SDK 35.

```sh
gradle assembleDebug testDebugUnitTest lintDebug
```

Utan konfiguration visar appen att en server saknas. Kamera, NFC och
registrering startar inte. För ett anslutet test anger du den privata
serverns DNS-namn, port och två olika SHA-256-värden i standard-base64
för den ordinarie och den förberedda reservnyckelns SPKI. Android måste
även lita på TLS-kedjan. Värdnamnet och nycklarna bestäms när appen byggs.

```sh
gradle assembleDebug -PlabHost="$HOSTNAME_LAB" -PlabPort=8765 \
  -PlabSpki="$SPKI" -PlabBackupSpki="$BACKUP_SPKI"
```

Servern behöver labbappens signerande certifikats SHA-256, egna
attesteringsrötter, aktuell spärrinformation, testpassets tillitskedja,
beslutade testvillkor och en separat databas. Certifikatet som signerar
APK-filen är skilt från serverns TLS-certifikat och telefonens nyckel.
Kopplingskoden på 43–128 tecken anges i appen. Bygg aldrig in den i appen.

## Prov på telefon

1. Kontrollera att telefonen har skärmlås, registrerad stark biometri,
   NFC och främre kamera. Prova även med NFC avstängt.
2. Ange koden och läs villkoren. Båda valen ska vara tomma från början.
   Bekräfta nyckeln och därefter samtycket med biometri. Appen sparar ett
   krypterat kvitto före överföringen. En osäker leverans visas som obekräftad.
3. Ange testpassets nummer och två datum. Följ [båda chipstegen](PASSPORT.md).
   Kontrollera att ett avbrott, ett annat testpass eller fel data stoppar provet.
4. Tillåt kameran och ta tre bilder i serverns ordning. Bekräfta överföringen.
   Servern kontrollerar ansikte och huvudrörelser. Appen godtar endast
   `PENDING_REVIEW` för den egna nyckeln och kräver avstängt utfärdande.
5. Under **Test-ID och samtycken** kan du kontrollera status, spärra ditt
   test-ID och återkalla ett samtycke. Kontrollera varje åtgärd även efter
   omstart. Spärr och återkallelse är separata åtgärder.
6. Avbryt vid varje steg och lägg appen i bakgrunden. Kontrollera att inga
   uppgifter återställs i formulären och att ett tidigare kvitto kan läsas.

## Begränsningar

Telefoner utan tillräcklig hårdvaruattestering kan inte registreras.
Kameran har manuell avtryckare. Serverns bedömning av biometri och
presentationsattacker behöver utvärderas på fysiska enheter. Passnumret
och datumen skrivs in manuellt. Ingen OCR ingår. Om telefonnyckeln
försvinner eller blir ogiltig behövs operatörens hjälp. Kvittona finns
lokalt, högst 32 per server. Avinstallation raderar lokala nycklar och
kvitton, men återkallar varken samtycke eller ett test-ID på servern.

Labbet har inga flöden för aktivering, QR-inloggning eller avtalsunderskrift.
APK-filerna är för intern provning. Se bibliotekens villkor i
[PASSPORT.md](PASSPORT.md) före eventuell distribution.
