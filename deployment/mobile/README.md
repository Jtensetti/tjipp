# Tjipp till App Store, Google Play, F-Droid och Obtainium

Kör kommandona från en ren arbetskopia av den granskade källrevisionen. Skripten laddar inte upp filer och ändrar inga butikskonton. Spara byggloggar, kontrollsummor, källrevision och utgåvor hos den som ansvarar för lanseringen. Katalogen `.local/mobile/` ignoreras av Git. Använd en separat arbetskopia för att bygga om samma versionsnummer.

## Adresser och publika nycklar

Vid en planerad rotation av de publika nycklarna i `deployment/transport-pins`, kör `python3 deployment/mobile/transport.py prepare` och granska ändringen av `android/release.properties`. Med nuvarande nycklar finns redan rätt fil i källträdet. Det behövs Python 3.10+ och OpenSSL med stöd för de angivna EC-kurvorna.

```sh
python3 deployment/mobile/transport.py check
python3 deployment/mobile/transport.py plist
python3 -m unittest discover -s deployment/mobile -v
```

Skriptet härleder fyra olika SHA-256-värden från publika SPKI-filer. Både `api.folkidentitet.se` och `sparr.folkidentitet.se` får en aktiv och en reservnyckel. Den separata spärradressen är `https://sparr.folkidentitet.se/revoke`. Den genererade iOS-filen ligger i `.local/mobile/TjippRelease.plist`. Jämför certifikaten hos driftsansvarig med rätt publika nyckel innan driftsättning. Ett lokalt filprov verifierar inte att servern redan använder dessa nycklar.

## iPhone

Välj Xcode 26 med iOS 26 SDK på en Mac. Installera organisationens certifikat och profiler lokalt i Xcode. Kontrollera App Attest för produktion och NFC Tag Reading för `se.openid.PassportCapture`. Ange teamets ID i den lokala miljövariabeln `APPLE_TEAM_ID`. Projektets versionsnummer måste stämma med de förväntade värdena.

```sh
python3 deployment/mobile/ios.py --team "$APPLE_TEAM_ID" --version 1.0.0 --build 124
```

Skriptet använder låsta Swift-paket och skapar ett Release-arkiv samt en lokal App Store Connect-export i `.local/mobile/ios-1.0.0-124/export/`. Det kontrollerar transportinställningar i arkivet och den exporterade appen, appens version, team, signatur, profiltyp, NFC, App Attest, felsökningsbehörighet och integritetsmanifest. Använd bara en export där skriptet slutförts och `SHA256SUMS` har skapats. Uppladdning sker separat via Xcode eller Transporter.

Använd [svenska butikstexter](metadata/sv) för namnet, undertiteln, beskrivningen, kampanjtexten och sökorden. Kontrollera aktuell support- och integritetsadress, tillgängligheten för granskare, skärmbilder, åldersklassning, uppgifter om behandling av personuppgifter samt exportfrågorna i App Store Connect före inlämning. Tre kamerabilder ingår i båda granskningsvägarna. Ange vilken behandling och lagring respektive väg innebär i den publicerade integritetspolicyn.

## Android

Använd JDK 17 eller 21, Gradle 8.11.1, Android SDK 36, Build Tools 35.0.0 och Command-line Tools. Sätt `ANDROID_HOME` till SDK-katalogen. Vid behov anger `GRADLE`, `ANDROID_BUILD_TOOLS` och `APKANALYZER` andra lokala sökvägar eller versionsval. Kontrollera den osignerade APK:n mot de oberoende byggena i releaseflödet före signering.

```sh
python3 deployment/mobile/android.py build
```

Skriptet kör ett rent bygge, kontrollerar APK:n med `distribution-audit.sh` och verifierar båda filernas adresser och nyckelvärden. Resultatet ligger i `.local/mobile/android-1.0.0-124/`. Koppla aldrig en signeringsnyckel till Gradle-projektet. Håll PKCS#12-filer utanför arbetskopian, läsbara endast för ägaren. Ange lokala filsökvägar, alias och de förväntade **publika certifikatens** SHA-256 i variablerna nedan. Ange lösenord direkt när signeringsverktyget frågar i terminalen.

```sh
python3 deployment/mobile/android.py sign \
  --apk-store "$APK_STORE" --apk-alias "$APK_ALIAS" --apk-sha256 "$APK_CERT_SHA256" \
  --upload-store "$UPLOAD_STORE" --upload-alias "$UPLOAD_ALIAS" --upload-sha256 "$UPLOAD_CERT_SHA256"
```

Signeringen kräver lokala nycklar och läser om kontrollsummorna. Efter signaturkontroll och jämförelse med de angivna certifikaten finns filerna i `signed/`.

- `tjipp-1.0.0.aab` är till för Google Play. Appaketet signeras med uppladdningsnyckeln. Google Play signerar installerade APK:er med appens distributionsnyckel.
- `tjipp-1.0.0.apk` är den signerade utgåvan för GitHub Releases, Obtainium och F-Droids reproducerbara bygge. Följ projektets [Android-anvisning](../../android/README.md) för tagg och F-Droid-metadata. Publicera den signerade APK:n som enda APK i utgåvan.
- [Serverns Android-policy](../../docs/drift/utfardande.md) stöder två distributionscertifikat. Ange direktdistributionens certifikat i `signingSha256`. Om Google Play använder ett annat certifikat, ange det i `playSigningSha256`. Utelämna det andra fältet när båda är lika. Uppladdningscertifikatet hör inte hemma i serverpolicyn.
- Prova registrering i varje kanal. Två godkända certifikat i servern ändrar inte Androids krav på kompatibla signaturer vid installation över en tidigare utgåva.

### F-Droid och Obtainium

Kör efter lokal signering i en ren arbetskopia på den granskade taggen `android-v1.0.0`. Ange SHA-256 för direktdistributionens **certifikat**. Skriptet kontrollerar att taggen pekar på aktuell revision, jämför kontrollsummorna för båda paketen och verifierar APK:ns version, inställningar och signatur. Det skriver två filer under `.local/mobile/android-1.0.0-124/channels/`.

```sh
python3 deployment/mobile/channels.py --apk-sha256 "$APK_CERT_SHA256"
```

Publicera den verifierade APK:n i GitHub-utgåvan med rubriken `Tjipp för Android 1.0.0` när driften och enhetsproven är klara. Kontrollera att den publika taggen har rätt revision och att den hämtade filens SHA-256 stämmer med `signed/SHA256SUMS`.

- **Obtainium** hämtar uppdateringar från GitHub Releases. Lägg länken i `obtainium.txt` på nedladdningssidan. [Importlänken](https://wiki.obtainium.imranr.dev/deep_links/) innehåller paketnamn, certifikatets SHA-256 och filter för stabila utgåvor och rätt APK. Kontrollera på telefonen att importen visar rätt källa och certifikat.
- **F-Droid** bygger från källkod. Kopiera `metadata/se.folkidentitet.tjipp.yml` till motsvarande sökväg i en förgrening av [fdroiddata](https://gitlab.com/fdroid/fdroiddata). Följ [F-Droids anvisningar](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/) för `fdroid rewritemeta`, `fdroid lint`, byggprov och en merge request. Kontrollera att F-Droid kan återskapa utgåvan från den publika källkoden och verifiera signaturen innan du länkar till appen där.

## Slutkontroll

Prova samma utgåva på fysiska telefoner med pass och nationellt id-kort. Kontrollera att båda vägarna tar tre bilder, att endast den automatiska vägen gör algoritmisk ansiktsjämförelse, att en manuell begäran väntar tills en granskare beslutar och att avbrutna begäranden hanteras korrekt. Prova även QR-kod, underskrift, spärr med verifieraren avstängd, sista giltighetsdag och uppgradering utan förlust av enhetsnyckeln.

Källor hos [Apple om export](https://developer.apple.com/documentation/xcode/customizing-your-distribution-method), [Apple om uppladdning](https://developer.apple.com/help/app-store-connect/manage-builds/upload-builds), [Android om kommandoradsbyggen](https://developer.android.com/build/building-cmdline) och [Android om appnycklar](https://developer.android.com/studio/publish/app-signing).
