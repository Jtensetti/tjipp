# Tjipp

iPhone-app för registrering, inloggning och underskrift med användarens enhetsnyckel.
Kräver iOS 16 eller senare. Tjänsten är under utveckling och saknar Digg-godkännande.

## Bygg

Öppna `PassportCapture.xcodeproj` i Xcode och välj schemat `PassportCapture`.
CI använder Xcode 16.4. Beroenden är låsta i `Package.resolved`.

```sh
python3 scripts/project.py
xcodebuild -resolvePackageDependencies -project PassportCapture.xcodeproj -scheme PassportCapture -onlyUsePackageVersionsFromResolvedFile
xcodebuild -project PassportCapture.xcodeproj -scheme PassportCapture -configuration Release -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build
```

För installation på telefon: välj utvecklingsteam och bundle-ID, aktivera NFC Tag
Reading och App Attest och använd en serverkonfiguration som godtar appens team
och identifierare. Apples signering och distributionsvillkor gäller separat.
Ett eget bygge får inte automatiskt tillgång till Tjipps tjänst.

## Test

```sh
xcodebuild -project PassportCapture.xcodeproj -scheme PassportCapture -destination 'platform=iOS Simulator,name=iPhone 16 Pro' CODE_SIGNING_ALLOWED=NO test
```

Simulatorn provar vyer och protokollbindningar. NFC, Secure Enclave och App Attest
kräver fysisk telefon. Åldersbevisens nyckelkomponent ingår; fullständig utgivning
och presentation från appen återstår. Ett källbygge är inte en publicerad apputgåva.

## Integration och licens

För anslutande tjänster, se [Folk-idP](https://github.com/Jtensetti/Folk-idP).
Koden får byggas och användas oförändrad enligt [licensen](LICENSE).
Ändringar kräver tillstånd. Produktionsåtkomst, support och priser regleras separat.
[Tredjepartskomponenter](THIRD_PARTY.md) behåller sina egna licenser.

## Signerade kodval och transportnycklar

Server och app använder version 2 för att sätta eller byta kod och för godkännanden som kräver kod. Appen lägger till 32 slumpbyte vid varje signering. Koden och slumpvärdet skickas endast i det TLS-skyddade slutanropet. Äldre appar kan fortfarande läsa status och spärra. Uppgradera servern innan nya kodoperationer öppnas.

En fysisk release kräver minst två olika, förvaltade EC-nycklar per aktiv värd. Verifiera den aktiva nyckeln genom driftens nyckelförvaltare och provkör reservnyckeln på en separat testadress. Samla deras **publika** nycklar i PEM-format. Kör från appkatalogen, med ett nytt utdatafilnamn:

```sh
python3 scripts/transport_pins.py prepare PassportCapture/Info.plist /tmp/TjippRelease.plist \
  --host api.folkidentitet.se wallet-active.pub wallet-standby.pub \
  --retired api.openid.tensetti.io \
  --host revoke.example.org revoke-active.pub revoke-standby.pub \
  --revocation-url https://revoke.example.org/revoke
```

Ersätt exempeladressen med den oberoende spärrmyndighetens verifierade adress. Ange `--retired` endast för en avvecklad miljö. En privat parningsvärd behöver ett eget `--host`. Ange `INFOPLIST_FILE=/tmp/TjippRelease.plist` i arkivbygget. Byggsteget kontrollerar appens färdiga Info.plist. ATS kontrollerar serverns certifikatkedja och dess publika lövnyckel. Under rotation måste en publicerad appversion redan känna igen nästa nyckel innan servern byter. Prova först reservnyckeln, separat spärr och återställning med en testidentitet.

Spärrbeviset binds till legitimations-ID, exakt plånboksursprung och separat spärradress. För flera miljöer i samma distribution ange `--authority-for VÄRD HTTPS-SPÄRRADRESS` en gång per plånbok. För en tidigare installation krävs en lyckad autentiserad hämtning av spärrkoden efter att drift har förberett den i rätt spärrregister. Verifiera spärr med en syntetisk legitimation när plånbokens värd är otillgänglig.
