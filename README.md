# Tjipp

iPhone-app för registrering, inloggning och underskrift med användarens enhetsnyckel.
Kräver iOS 16 eller senare. Tjänsten är under utveckling och saknar Digg-godkännande.

## Utvecklingsbygge 0.2.0 (118)

Detta bygge utgår från [iPhone-version 117](https://github.com/Jtensetti/openID/pull/73)
i revision `9264e10`. Det behåller [Tjipps utseende](DESIGN.md), val av
anslutning och separat lagring av nycklar och kvitton per miljö.
Kortet under Mitt ID kan vändas för id-kontroll på plats. Den avslutade
telefonpiloten startas inte om vid uppdatering. Nya anslutningar kräver
egen kopplingskod och en kompatibel server.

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

## Enhetsbundet ID för en användare

Bygge 120 läser samma profil som 119. När Tjipp öppnas hämtas status med
telefonens befintliga nyckel. Framsidan visar namn och profilbild när
kontrollen lyckats. Tryck på kortet för att visa en ny QR-kod. Skanna med
kameran på en annan telefon och jämför sex siffror. En kod gäller i högst
90 sekunder. En ny kod ersätter den gamla. Det privata ID:t saknar slutdatum
och spärras via **Inställningar → Spärra mitt ID**.

Kortet och den anslutna läsaren använder samma vyer men har olika rättigheter.
Mobilkamerans länk verifierar status i Tjipp. Namn och bild stannar på
innehavarens telefon. Ingen tjänst får identitetsuppgifter, åldersbevis,
inloggning eller underskrift genom länken. Aktivitet visar lokala händelser
sedan senaste upplåsningen. Att en kod skapades säger inget om en skanning.

## ID på plats med ansluten läsare

När servern anger `meetingPortraitAvailable` i registreringsinformationen kan du
välja att spara chipets originalbild krypterad för kontroll på plats. Valet är
avstängt från början och ingår bara vid ett aktivt val i den App Attest-skyddade
passavläsningen. Utan originalbild kan du fortfarande logga in. Du kan radera
originalbilden under Inställningar → Personuppgifter. Den lilla profilbilden
finns kvar.

1. Lås upp ett aktivt test-ID och tryck på kortet under Mitt ID. QR-koden visar
   en slumpmässig referens i högst 90 sekunder. En äldre profil utan originalbild
   kan inte visa läsarens kod för bilddelning.
2. Låt kontrollanten skanna med sin anslutna läsare. Appen frågar servern om
   koden har skannats var tredje sekund. Du kan även uppdatera manuellt.
3. Kontrollera mottagaren och jämför de sex siffrorna på båda skärmarna.
   Avbryt vid minsta avvikelse. Delning av namn och bild kräver ett eget
   godkännande med Face ID, Touch ID eller enhetskod.
4. Kontrollanten ska jämföra bilden från utfärdaren på sin egen skärm med
   personen framför sig. En ny kontroll kräver en ny skanning.

Simulatorns `--meeting-preview` visar syntetiska vyer. Välj Uppdatera för att
visa mottagare och kod eller starta med `--expired` för utgången kod.
Kontrollera även avbrott, låsning, spärr, radering och två verkliga enheter i
en avskild testmiljö innan pilotbruk. Funktionen saknar Digg-godkännande.

## Integration och licens

För anslutande tjänster, se [Folk-idP](https://github.com/Jtensetti/Folk-idP).
Koden får byggas och användas oförändrad enligt [licensen](LICENSE).
Ändringar kräver tillstånd. Produktionsåtkomst, support och priser regleras separat.
[Tredjepartskomponenter](THIRD_PARTY.md) behåller sina egna licenser.
