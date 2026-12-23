# Tjipp

iPhone-app för registrering, inloggning och underskrift med användarens enhetsnyckel.
Kräver iOS 16 eller senare. Tjänsten är under utveckling och saknar Digg-godkännande.

## iPhone 0.2.0 (123)

Mitt ID visar kortet. Välj **Legitimera → Skanna QR-kod** för att läsa en
kod från en tjänst. Vid upplåsning hämtas ID-status automatiskt. Vid behov
väljer du **Inställningar → Hämta ID-status**. Visningskortets giltighet
kontrolleras separat och påverkar inte rätten att godkänna en begäran.

Om namnet har fler än två delar kan du välja **Inställningar → Tilltalsnamn**.
Kontrollera efternamnet och välj hur namnet ska visas. Vid flera möjliga
förnamn säger appen ”Hej!” tills du valt namn. Valet sparas i telefonens
nyckelring per registrering. Det ändrar bara hälsningen och kortets framsida.
Ingen uppgift hämtas från SPAR. Välj **Hela namnet** för att ta bort valet.


Bygge 122 förenar 120 och 121 i samma app med oförändrat bundle-ID och
separata nyckelringar. Nyinstallationer börjar på Folkidentitet. Ett sparat
val av anslutning behålls. En befintlig privat kortprofil läses under samma
nyckel som tidigare. Aktivering för en förberedd telefon och separat spärr
finns i Inställningar. Visningskortets kontroll går enbart till två fasta
AWS-sökvägar över systembetrodd TLS. Kortet kan öppna skannern men ger
ingen behörighet att logga in eller skriva under. Endast ordinarie tjänst
kan returnera ett aktivt ID och en matchande begäran. En egen kod för
visningskortet gäller i högst 90 sekunder och delar inte foto eller namn.

Med ett aktivt ID öppnar **Skanna QR-kod** bakkameran under
Legitimera. Starta själv inloggningen eller underskriften hos
testtjänsten. Skanning hämtar en begäran. Granska mottagare, kontrollkod
och eventuell underskriftstext innan du godkänner. På samma telefon kan
du öppna Tjipp från tjänsten eller klistra in en Tjipp-länk under Legitimera.

Kamera, inklistring och applänk accepterar exakt openid://request/ följt
av 64 gemena hextecken. ID på plats använder ett annat format. Skanningen
väljer aldrig server eller godkänner en begäran. Bygg på samma betrodda
serverkonfiguration som tidigare. Bevara appens identitet, nyckelring,
team och transportnycklar vid uppdatering och jämför eventuella lokala
ändringar före installation. Den tidigare telefonpiloten är avslutad.

Under Inställningar finns Användarvillkor samt Personuppgifter och säkerhet.
Översikterna ersätter inte [informationen inför registrering](../docs/drift/registreringsinformation.md).
Ett sparat kvitto visar versionen för just det registreringsförsöket.

## Registrering med svenskt pass eller nationellt id-kort

Välj handling efter att du läst registreringsinformationen. Skanna passets
fotosida (TD3) eller baksidan av Polisens nationella id-kort (TD1). Om kameran
inte kan läsa kodraderna kan du ange dokumentnummer, födelsedatum och sista
giltighetsdag själv. För id-kort används kortnumret på framsidan med åtta eller
nio tecken. Den sexsiffriga CAN-koden används inte.

Håll telefonens överkant mot samma handling två gånger. Först läser appen
DG1, DG2, DG14 och SOD. Den kontrollerar att handlingen matchar valet och
de angivna uppgifterna. Servern avgör typ och äkthet från chipunderlaget
och utför den andra kontrollen direkt mot chipet via telefonen. Båda
kontrollerna krävs även vid manuell inmatning. Servern måste ha stöd för
svenska nationella id-kort innan de kan användas.

Fotot från ett nationellt id-kort används bara vid identitetskontrollen.
För sådana registreringar visas inget foto i Mitt ID och funktionen ID på
plats är avstängd. Registrering med pass behåller sitt särskilda fotoval.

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

MRZ-testerna använder offentliga provkort från PRADO
[SWE-BO-04001](https://www.consilium.europa.eu/prado/sv/SWE-BO-04001/index.html)
och [SWE-BO-03002](https://www.consilium.europa.eu/prado/sv/SWE-BO-03002/index.html).
De kontrollerar formaten oberoende av utgångsdatum. Före lansering behöver
en fysisk iPhone provas med en giltig handling av varje typ i testmiljön.
Kontrollera kameran, manuell inmatning, båda läsningarna och att byte av
handling eller avbruten NFC-session stoppar registreringen. Kontrollera
även att Mitt ID saknar foto och möjlighet till bilddelning efter registrering
med nationellt id-kort. Spara inga skärmbilder eller dokumentuppgifter från provet.

## ID på plats (testmiljö)

Om servern anger `meetingPortraitAvailable` kan användaren välja att spara chipets originalbild krypterad. Valet är avstängt från början och kan raderas under Inställningar → Personuppgifter.

1. Tryck på **Vänd kortet för id-kontroll på plats** under Mitt ID. QR-koden gäller i högst 90 sekunder.
2. Kontrollanten skannar med sin läsare. Jämför mottagare och de sex siffrorna på båda skärmarna.
3. Delning av namn och bild kräver Face ID, Touch ID eller enhetskod.
4. Kontrollanten jämför utfärdarens bild med personen. Ny kontroll kräver ny skanning.

Simulatorn: `--meeting-preview`, och `--expired` för utgången kod.

## QR-prov på telefon

- Prova skannern under Legitimera med en egen inloggning och en underskrift
  i testmiljön. Kontrollera att skanning bara öppnar granskningen.
- Prova nekad kameraåtkomst, avbrott, låsning, utgången kod, en vanlig
  webbadress, en kod utanför ramen och flera koder i bild. Inget ska godkännas automatiskt.
- Tryck på foto, namn och övriga delar av kortet. Bara raden för kontroll
  på plats ska vända det. Kontrollera att en sådan kod avvisas av skannern.
- Använd testuppgifter. Spara inga skärmbilder av riktiga koder eller kvitton.

## Licens

[EUPL-1.2](../LICENSE). [Tredjepartskomponenter](THIRD_PARTY.md) behåller sina egna licenser.

## Kodval och transportnycklar

Att sätta eller byta kod, och godkännanden som kräver kod, signeras av enhetsnyckeln (version 2). Uppgradera servern före appen.

En release kräver två förvaltade EC-nycklar per värd. Bygg en release-plist från de publika nycklarna:

```sh
python3 scripts/transport_pins.py prepare PassportCapture/Info.plist /tmp/TjippRelease.plist \
  --host api.folkidentitet.se wallet-active.pub wallet-standby.pub --retired api.openid.tensetti.io \
  --host revoke.example.org revoke-active.pub revoke-standby.pub \
  --revocation-url https://revoke.example.org/revoke
```

Bygg arkivet med `INFOPLIST_FILE=/tmp/TjippRelease.plist`. Vid rotation måste den publicerade appen redan känna nästa nyckel innan servern byter.
