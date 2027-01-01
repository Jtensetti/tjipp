# Tjipp för Android

Android-appen har paketnamnet `se.folkidentitet.tjipp` och kräver inga Google Play-tjänster.
Bygg APK för F-Droid och Obtainium och AAB för Google Play från samma källkod.

- **Registrering.** Läs två gånger med NFC från svenskt pass eller nationellt id-kort.
  Båda vägarna kräver en hårdvaruskyddad nyckel, en signerad överenskommelse och tre bilder.
  Automatisk analys kan ge ett aktivt ID när samtliga kontroller har godkänts.
  Vid manuellt val tar en människa ställning till samma bilder. Ingen ansiktsanalys
  körs på telefonen. Ett väntande ärende kan avbrytas under Dina samtycken.
- **Mitt ID.** Personligt tilltalsnamn, giltighet till sista dokumentdagen i
  svensk tid och foto för passprofiler. Originalbild för ID på plats är ett separat,
  frivilligt val när tjänsten stöder det. Kortprofiler saknar porträtt.
- **Legitimera.** Skanna en QR-kod med den bakre kameran, klistra in en Tjipp-länk
  eller öppna den i appen. Bara `openid://request/<id>` accepteras. Den första
  bekräftelsen hämtar ärendet. Varje beslut kräver separat bekräftelse.
- **Aktivitet och Inställningar.** Händelser, säkerhetskod, samtycken, spärr och
  radering av spärrad nyckel. Åtta färger med matchande appikoner, fyra mönster och ljust eller mörkt systemtema.

### Skillnader att kontrollera före distribution

Kontrollera den lokala avläsningen av dokumentets kodrader i olika ljus och vinklar.
Jämför skärmarna med iPhone och kontrollera att hemskärmen uppdaterar ikonen
när användaren byter färg. Androids startskärm kan behöva tid att uppdateras.
Prova NFC, nyckelattestering, båda registreringsvägarna, QR och spärr
på fysiska enheter mot rätt tjänst innan en release lämnas in.

## Bygga

Använd Android SDK 36, Build Tools 35.0.0, Gradle 8.11.1 och JDK 21 för testerna.

```sh
gradle assembleDebug testDebugUnitTest lintDebug assembleRelease bundleRelease
```

`release.properties` anger tjänsten och TLS-pinnarna för appen.
På `https://api.folkidentitet.se` används ingen kopplingskod. En annan
adress kräver en egen konfiguration och en kod. Ange `-Ptjipp.origin=`
för ett helt okopplat bygge. Ett explicit `-Ptjipp.origin=https://…` kräver
egna `-Ptjipp.serverSpki=…` och `-Ptjipp.serverBackupSpki=…`. Samma regel
gäller separat spärrtjänst. Bygget vägrar en adress utan två olika pinnar.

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
   Ubuntuversioner och kräver identiska APK:er. Hämta osignerad APK och AAB
   samt `SHA256SUMS` från GitHub Actions. Releaseutkastet har inga bilagor.
4. **Signering lokalt.**
   ```sh
   ./release.sh tjipp-X.Y.Z-unsigned.apk tjipp-release.p12 tjipp <certifikatets SHA-256>
   gh release upload android-vX.Y.Z tjipp-X.Y.Z.apk --repo Jtensetti/tjipp
   ```
   Alternativt kan du signera båda filerna med `deployment/mobile/android.py sign`
   enligt [distributionsguiden](../deployment/mobile/README.md).
   Lägg bara den signerade APK-filen i utkastet innan du publicerar det.

**Google Play** använder den signerade appbundlen från
`build/outputs/bundle/release/Tjipp-release.aab`. Håll isär uppladdningsnyckeln och
appens signeringsnyckel. Använd appens verkliga signeringscertifikat när du
konfigurerar serverns attestering för enheter som installerar via Play.

**Obtainium och F-Droid** kan använda samma signerade APK. Efter signering med
`deployment/mobile/android.py` skapar [distributionsguidens skript](../deployment/mobile/README.md#f-droid-och-obtainium)
en importlänk för Obtainium och metadata för F-Droid.
Vid manuell konfiguration i Obtainium använder du `https://github.com/Jtensetti/tjipp`.
Filtrera på rubriker som börjar med `Tjipp för Android ` och kontrollera certifikatets
SHA-256. Obtainium använder bara taggen som rubrik när utgåvan saknar titel.

Om du har signerat separat med `release.sh` kan du skapa F-Droids metadata
genom att spara utdata från `python3 fdroid.py tjipp-X.Y.Z.apk --fingerprint
<SHA-256> --commit <taggens commit>` i `metadata/se.folkidentitet.tjipp.yml`.
Lämna en merge request till [fdroiddata](https://gitlab.com/fdroid/fdroiddata)
för granskning och kontroll av reproducerbarheten.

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

Välj pass (TD3) eller nationellt id-kort (TD1). Skanna kodraderna med kameran
eller skriv in handlingens nummer, födelsedatum och sista giltighetsdag.
Skanningen sker på telefonen. Appen fyller i fälten först efter två lika
avläsningar med giltiga kontrollsiffror. Kontrollera fälten före chipläsning.
Kortnumret har åtta eller nio tecken.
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

### Källor för teckenigenkänningen

`DocumentScan` använder binära mallar av bokstäver, siffror och utfyllnadstecknet i
[OCR-B av Norbert Schwarz](https://ctan.org/tex-archive/fonts/ocr-b), som får
användas fritt. Matthew Skalas [konvertering till TrueType](https://github.com/GravityPDF/mpdf-core-fonts/blob/master/ocrbinfo.txt)
är public domain. [ocrb10.ttf](https://github.com/GravityPDF/mpdf-core-fonts/blob/master/ocrb10.ttf)
har SHA-256 `d8eaa9c03541879df82d8fea466278dcc82eaed1881b67a4efb4ff13e946582e`.
Typsnittsfilen följer inte med appen. Mallarna skapades med Java2D i 96 punkter
utan kantutjämning. Varje tecken beskars till sin kontur och samplades i mitten
av 12 × 16 rutor i radordning. Varje rad börjar till vänster och den första
rutan motsvarar den minst signifikanta biten i det första av tre 64-bitarstal.

## Licenser

Appen är EUPL-1.2. I APK:n ingår [JMRTD 0.8.11](https://repo.maven.apache.org/maven2/org/jmrtd/jmrtd/0.8.11/),
[SCUBA 0.1.2](https://repo.maven.apache.org/maven2/net/sf/scuba/) och
[cert-cvc 1.4.13](https://repo.maven.apache.org/maven2/org/ejbca/cvc/cert-cvc/1.4.13/)
(LGPL; källkoden finns i länkarna och appen kan byggas om med ändrade bibliotek),
[Bouncy Castle 1.87](https://repo.maven.apache.org/maven2/org/bouncycastle/) (MIT)
samt [ZXing Core 3.5.3](https://github.com/zxing/zxing/tree/zxing-3.5.3/core) (Apache-2.0).
Testerna använder JUnit 4.13.2 (EPL-1.0), Robolectric 4.16.1 (MIT) och
JSON-java 20250517; de följer inte med i appen.
