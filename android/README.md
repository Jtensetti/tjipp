# Tjipp för Android

En app, `se.folkidentitet.tjipp`, utan Google-tjänster. Samma bygge går till
F-Droid, Obtainium och senare Play.

- **Registrering:** samtycke, telefonens hårdvarunyckel med attestering, två
  NFC-läsningar av svenskt pass eller nationellt id-kort från Polisen och tre
  ansiktsbilder. Slutar i `PENDING_REVIEW`. ID:t aktiveras manuellt som på iPhone.
- **Mitt ID:** status, namn och aktivitet. Passprofiler visar även passfoto.
  Id-kortets porträtt används bara för identitetskontrollen.
- **Legitimera och skriv under:** öppnas via `openid://request/<id>` (QR-kod med
  telefonens kamera eller länk). Kontrollkod, text att skriva under och vid behov
  säkerhetskod. Varje godkännande kräver biometri.
- **Inställningar:** kopplingskod, säkerhetskod, samtycken, spärr, ta bort spärrad
  nyckel och kontroll av telefonen.

Inte ännu: ID på plats och åldersbevis.

## Bygga

Java 17 (21 för Robolectric), Android SDK 35, Gradle 8.11.1.

```sh
gradle assembleDebug testDebugUnitTest lintDebug
```

Utan `release.properties` byggs en okopplad app som inte kontaktar någon server.
Servern och dess TLS-pinnar anges i `release.properties` (mall:
`release.properties.example`) eller med `-Ptjipp.origin=... -Ptjipp.serverSpki=...
-Ptjipp.serverBackupSpki=...`. Bygget vägrar en adress utan två olika pinnar.

En pinne är base64 av SHA-256 över serverns publika nyckel (SPKI):

```sh
openssl pkey -pubin -in active.pub -outform der | openssl dgst -sha256 -binary | base64
```

Publicera alltid en reservnyckel i appen innan servern byter nyckel.

## Release

1. **Nyckel, en gång.** Skapa signeringsnyckeln på din egen dator och spara en
   kopia offline. Förlorad nyckel betyder att alla måste installera om.
   ```sh
   keytool -genkeypair -keystore tjipp-release.p12 -storetype PKCS12 -alias tjipp \
     -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Folkidentitet,C=SE"
   ```
   Certifikatets SHA-256 (`keytool -list -v -keystore tjipp-release.p12`) blir
   `signingSha256` i serverns Android-policy och publiceras på folkidentitet.se.
2. **Version.** Höj `versionCode` och `versionName` i `build.gradle`, uppdatera
   `release.properties`, committa och tagga `android-vX.Y.Z`.
3. **Bygge.** Workflowen *Android release* bygger två gånger på olika
   Ubuntuversioner, kräver identiska APK:er och lägger den osignerade i ett
   release-utkast.
4. **Signering lokalt.**
   ```sh
   ./release.sh tjipp-X.Y.Z-unsigned.apk tjipp-release.p12 tjipp <certifikatets SHA-256>
   gh release upload android-vX.Y.Z tjipp-X.Y.Z.apk --repo Jtensetti/tjipp
   ```
   Publicera sedan utkastet.

**Obtainium:** lägg till `https://github.com/Jtensetti/tjipp` och filtrera på
taggar som börjar med `android-v`. Android vägrar uppdateringar med annan nyckel.

**F-Droid:** `python3 fdroid.py tjipp-X.Y.Z.apk --fingerprint <SHA-256> --commit
<taggens commit>` skriver `metadata/se.folkidentitet.tjipp.yml`. Lägg den i en
merge request till [fdroiddata](https://gitlab.com/fdroid/fdroiddata). F-Droid
bygger från källkoden och publicerar vår signerade APK om bygget är identiskt.

## Kontroller i CI

| Kontroll | Vad |
| --- | --- |
| `reproducible.sh` | Två rena byggen i olika tidszoner ger samma APK. CI jämför även Ubuntu 22.04 mot 24.04. |
| `signing-test.sh` | Signering är deterministisk; fel nyckel avvisas. |
| `distribution-audit.sh` | Rätt paket, inte debug, bara INTERNET, BIOMETRIC, CAMERA och NFC, nätverkskonfiguration, inga Play-tjänster. |
| `smoke.py` | Okopplad app på emulator (API 29 och 35) utan Google-tjänster. |
| `testDebugUnitTest` | Robolectric på API 28 och 35, okopplad och kopplad. |
| `verification/android_interop.py` | Appens protokollkod mot serverkoden, även över TLS. |

NFC, Keystore, biometri och kamera måste provas på en riktig telefon.

## Chipläsning

Välj pass (TD3) eller nationellt id-kort (TD1) och skriv in handlingens nummer,
födelsedatum och sista giltighetsdag. Kortnumret har åtta eller nio tecken.
Appen behöver varken personnumret eller CAN-koden för att öppna chipet.

JMRTD använder uppgifterna för PACE (ECDH-GM, AES, parametrar 12–18) utan
reserv till BAC. Appen kontrollerar att DG1 stämmer med valet och inmatningen.
För svenska id-kort kontrolleras även de fyra kontrollsiffrorna i TD1.
SOD, DG1, DG14 och DG2 skickas oförändrade. Servern avgör handlingstypen utifrån
signerad DG1 och styr chipautentiseringen vid andra läsningen. Appen godtar
bara de kommandon `ChipSession` tillåter. Varje steg väntar högst 45 sekunder
på kontakt och avbryts efter 70.

Testa båda läsningarna på fysisk telefon med båda handlingstyperna före release.
Kontrollera att byte av handling mellan läsningarna avvisas, att passprofilen
fortfarande visar foto och att kortprofilen fungerar utan porträtt även efter
aktivering. Testerna i `DocumentTypeTest` täcker DG1 med data från svenska
provkort ([2021](https://www.consilium.europa.eu/prado/sv/SWE-BO-03002/index.html)
och [2022](https://www.consilium.europa.eu/prado/sv/SWE-BO-04001/index.html)).

## Licenser

Appen är EUPL-1.2. I APK:n ingår [JMRTD 0.8.11](https://repo.maven.apache.org/maven2/org/jmrtd/jmrtd/0.8.11/),
[SCUBA 0.1.2](https://repo.maven.apache.org/maven2/net/sf/scuba/) och
[cert-cvc 1.4.13](https://repo.maven.apache.org/maven2/org/ejbca/cvc/cert-cvc/1.4.13/)
(LGPL; källkoden finns i länkarna och appen kan byggas om med ändrade bibliotek),
samt [Bouncy Castle 1.87](https://repo.maven.apache.org/maven2/org/bouncycastle/) (MIT).
Testerna använder JUnit 4.13.2 (EPL-1.0), Robolectric 4.16.1 (MIT) och
JSON-java 20250517; de följer inte med i appen.
