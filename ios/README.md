# Tjipp

iPhone-app för registrering, inloggning och underskrift med användarens enhetsnyckel.
Kräver iOS 16 eller senare.

## iPhone 1.0.0 (124)

Utgåvan ansluter till `https://api.folkidentitet.se` utan manuell serverinställning
eller kopplingskod. Bundle-ID är `se.openid.PassportCapture`. Folkidentitets
nycklar och kvitton ligger kvar i samma nyckelring. Appen läser inte in nycklar
eller inställningar från en annan server.

Efter en godkänd chipkontroll tas tre bilder i den ordning som servern begär.

- **Automatisk ansiktsanalys** kräver ett aktivt samtycke. Vid godkända kontroller
  visar appen ett aktivt ID efter serverns bekräftelse.
- **Manuell granskning** visas när tjänsten erbjuder det. Du trycker själv på
  kameraknappen för varje bild. Appen gör ingen automatisk ansiktsanalys.
  En handläggare behöver godkänna ansökan. Du kan avbryta ett väntande ärende
  via registreringskvittot.

Inget val är förkryssat. Båda vägarna kräver App Attest, skyddad enhetsnyckel
och kontroll av chipet. Ett aktivt ID gäller till och med handlingens sista
giltighetsdag i svensk tid. Appen visar bara ett aktivt ID när tjänsten
bekräftar utfärdandet. Före granskning kan du varken legitimera dig eller skriva under.

Mitt ID visar kortet och sista giltighetsdag. Välj **Legitimera → Skanna QR-kod** för att läsa en
kod från en tjänst. Vid upplåsning hämtas ID-status automatiskt. Vid behov
väljer du **Inställningar → Hämta ID-status**. Under Inställningar kan du också spärra ditt ID.

Om namnet har fler än två delar kan du välja **Inställningar → Tilltalsnamn**.
Kontrollera efternamnet och välj hur namnet ska visas. Vid flera möjliga
förnamn säger appen ”Hej!” tills du valt namn. Valet sparas i telefonens
nyckelring per registrering. Det ändrar bara hälsningen och kortets framsida.
Ingen uppgift hämtas från SPAR. Välj **Hela namnet** för att ta bort valet.

Befintliga privata visningskort från äldre versioner kan bara spärras.
För dessa kort finns en separat spärrväg kvar till den tidigare AWS-tjänsten.
Ingen ny registrering, statuskontroll eller QR-kod går via den vägen.
Slutför äldre spärrar eller flytta även den tjänsten innan AWS avvecklas.
Äldre registreringar blir aldrig automatiskt skarpa Tjipp.

Med ett aktivt ID öppnar **Skanna QR-kod** bakkameran under
Legitimera. Starta själv inloggningen eller underskriften hos
tjänsten. Skanning hämtar en begäran. Granska mottagare, kontrollkod
och eventuell underskriftstext innan du godkänner. På samma telefon kan
du öppna Tjipp från tjänsten eller klistra in en Tjipp-länk under Legitimera.

Kamera, inklistring och applänk accepterar exakt openid://request/ följt
av 64 gemena hextecken. ID på plats använder ett annat format. Skanningen
väljer aldrig server eller godkänner en begäran. Bygg på samma betrodda
serverkonfiguration som tidigare. Bevara appens identitet, nyckelring,
team och transportnycklar vid uppdatering och jämför eventuella lokala
ändringar före installation.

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

Fotot från ett nationellt id-kort används bara vid identitetskontrollen, även vid manuell granskning.
För sådana registreringar visas inget foto i Mitt ID och funktionen ID på
plats är avstängd. Vid automatisk passregistrering kan du välja att spara originalbilden om tjänsten erbjuder ID på plats.

## Bygg

Öppna `PassportCapture.xcodeproj` i Xcode och välj schemat `PassportCapture`.
Beroenden är låsta i `Package.resolved`. Kör följande från mappen `ios` för
ett osignerat simulatorbygge.

```sh
python3 scripts/project.py
xcodebuild -resolvePackageDependencies -project PassportCapture.xcodeproj -scheme PassportCapture -onlyUsePackageVersionsFromResolvedFile
xcodebuild -project PassportCapture.xcodeproj -scheme PassportCapture -configuration Debug -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

Använd [släppverktyget](../deployment/mobile/README.md) för ett signerat arkiv.
Utgåvan kräver App Attest i produktion, NFC Tag Reading, rätt team och bundle-ID
samt TLS-nycklar för ordinarie tjänst och separat spärrtjänst. Kontrollera
`PrivacyInfo.xcprivacy` och uppgifterna i App Store Connect mot aktuell
datahantering, inklusive granskningens lagringstider, före publicering.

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

## ID på plats

Vid automatisk passregistrering med `meetingPortraitAvailable` kan användaren välja att spara chipets originalbild krypterad. Valet är avstängt från början och kan raderas under Inställningar → Personuppgifter.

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

## Kontroll på telefon före utgivning

- Kontrollera båda registreringsvägarna med giltigt pass respektive nationellt
  id-kort. Kontrollera att byte av metod rensar tidigare dokumentuppgifter och
  fotoval. Ingen begäran ska kunna godkännas under manuell granskning.
- Jämför visat giltighetsdatum med handlingen även när telefonen står i en annan
  tidszon. Kontrollera att kortet avaktiveras vid svensk midnatt.
- Kontrollera att ett avbrutet manuellt ärende inte kan godkännas. Prova
  permanent spärr och återregistrering med separat nyckel.
- Kontrollera att äldre visningskort kan spärras men varken aktiveras eller visas.

## Kodval och transportnycklar

Att sätta eller byta kod, och godkännanden som kräver kod, signeras av enhetsnyckeln
(version 2). Uppgradera servern före appen. Utgåvan kräver två förvaltade
EC-nycklar per värd. De publika nycklarna finns i
[`deployment/transport-pins`](../deployment/transport-pins).
Vid rotation måste den publicerade appen känna till nästa nyckel innan servern byter.
