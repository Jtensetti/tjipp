# ID på plats

Innehavaren vänder kortet under **Mitt ID**. Kontrollanten läser av en ny
QR-kod vid varje möte och jämför ansiktet med bilden på sin egen skärm.
Ingen ska godta framsidan, animationen eller en skärmbild som legitimation.
Se [arbetsgång för kontrollanten](../verification/meeting-reader/README.md).

Det här är en privat pilot med syntetiska prov. **Ingen verklig källa för
styrkt bilddatum eller tillitsnivå är ansluten.** Utan den källan kan
Tjipp inte lämna ut en bild i detta flöde. Funktionen är avstängd som
standard. Den är inte granskad eller godkänd av Digg.

## Vilka kontroller gäller?

| Krav | Så tillämpas det i piloten |
| --- | --- |
| K5.3 | [Utkastet till tillägg i utfärdardeklarationen](../company/id-pa-plats.md) anger att kontrollanten måste läsa av legitimationen elektroniskt vid varje möte och jämföra ansiktet med bilden på sin egen skärm. En fullständig deklaration behöver fastställas och publiceras. |
| K9.1 | Innehavaren väljer separat om originalbilden får sparas. App Attest binder valet till samma passavläsning och enhetsnyckel. Servern använder originalbilden som extraherats ur signerad DG2, efter kontroll av dokument, spärrlista, chip, enhetsnyckel och ansiktsprov. En separat betrodd källa måste intyga bilddatum och identifiering på nivå 3 eller 4. |
| K7.1 och K7.2 | Innehavaren bekräftar mottagare, syfte och jämförelsekod med en ny enhetssignatur. Servern kontrollerar giltighet och spärr även vid utlämning. Kontrollen överlever varken omstart eller byte av profil. |
| K9.2 | Vid utlämning krävs ett nytt signerat besked om den utfärdade legitimationens nivå. Både utfärdare och läsare kontrollerar bildens ålder. Läsaren verifierar en Ed25519-signatur över bland annat bilden, mötet, mottagaren, koden och läsarens slumpvärde. |

Källor är [Diggs tillitsramverk, avsnitt 7 och 9](https://www.digg.se/digitala-tjanster/e-legitimering/om-e-legitimering/tillitsnivaer-for-e-legitimering/tillitsramverk-for-svensk-e-legitimation)
och [vägledningen till K9.1 och K9.2](https://www.digg.se/digitala-tjanster/e-legitimering/om-e-legitimering/tillitsnivaer-for-e-legitimering/tillitsramverk-for-svensk-e-legitimation/vagledning-for-utfardare).
Tidsgränser, datumtolkning, meddelanden och nyckelformat nedan är pilotens egna val.

## Förlopp

| Steg | Vem kan fortsätta? | Villkor och resultat |
| --- | --- | --- |
| Registrering | Innehavaren | Valet är avstängt från början. En kompatibel server anger `meetingPortraitAvailable` i registreringsinformationen. Bara ett aktivt val lägger `meetingPortrait: true` i det attesterade chipunderlaget. Vid uteblivet bevis avbryts det försöket. Det går att registrera ett vanligt ID utan tillägget. |
| Öppna | Innehavaren | Signerad `meeting-open` skapar en slumpmässig 256-bitars referens för ett aktivt ID. Tidigare kod ersätts. QR-formatet är `tjipp:meeting:v1:` följt av 64 gemena hextecken. Giltighet högst 90 sekunder. |
| Skanna | En registrerad läsare | POST `/meeting/claim` binder mötet till läsarens identitet och nonce. Första anspråket vinner. Svaret innehåller sex siffror och sluttid. |
| Jämför | Innehavaren | Signerad `meeting-status` visar mottagarens registrerade namn, syftet och samma siffror. Vid avvikelse eller oönskad delning väljs Avbryt, `meeting-cancel`. |
| Godkänn | Innehavaren | Efter ny lokal användarverifiering binder `meeting-share` beslutet till visad mottagare, syfte, kod och mötesreferens. Vanlig inloggning och dokumentunderskrift kan inte godkänna bilddelning. |
| Hämta | Samma läsare | POST `/meeting/collect` med samma id och nonce ger PENDING fram till godkännandet. Den godkända referensen förbrukas före beviskontrollen. Vid fel behövs en ny kontroll. Svaret innehåller namn, originalbild, bilddatum, format och bindningsuppgifter. Läsaren visar resultatet i högst 30 sekunder. |
| Radera | Innehavaren | Signerad `meeting-delete` tar bort den separata bilden. Lokal spärr, nyckelersättning och återkallelse av det bundna registreringskvittot tar också bort bilden. En redan överförd bild kan inte återkallas. |

Läsaren använder HTTPS, exakt Origin och en separat bärartoken per läsare.
QR-koden innehåller varken en identitet, en bild, en URL eller en hemlighet
som ensam medger utlämning. En vidarebefordrad kod kan ändå utnyttjas för
att störa ett möte. Kontrollanten behöver alltid jämföra ansiktet på plats.

## Originalbilden

SQLite lagrar JPEG eller JPEG 2000 utan omkodning i `meeting_portraits`.
AES-256-GCM skyddar bilddelarna och en separat förteckning. Identitet,
enhetsnyckel och profilversion ingår i bindningen. Längd, ordning och
SHA-256 kontrolleras vid läsning. Minst ett oförändrat original krävs.
En äldre miniatyr, selfie eller skärmbild kan aldrig uppgraderas.

Originalet följer profilens gallring och tas bort vid återställning.
Pilotens backupverktyg tar bort originalen ur den färdiga kopian.
Registerutdraget visar att ett original finns. Ett eventuellt utlämnande av
själva bilden i ett rättighetsärende behöver hanteras separat.
Händelseloggen skiljer godkännande från utfärdarens utlämning.
Den intygar inte att en människa genomfört den visuella jämförelsen.

Befintlig SAML-testtjänst begär fortfarande den förminskade profilbilden.
Detta behöver hanteras separat före allmän användning. Det nya originalet
skickas aldrig via ordinarie inloggnings- eller underskriftsflöden.

## Privat körning

Använd den [privata servern](../verification/README.md) med en enda
SQLite-worker, produktionsattestering, aktiv kontroll av huvudrörelser,
aktuell spärrlista och en beslutad registreringspolicy som täcker ändamålet.
Ordinarie kontroller för nyregistrering gäller fortfarande. Publik beta och
PostgreSQL saknar stöd. Lägg endast till `meetingConfigFile` i serverns
konfiguration när en verifierad beviskälla finns. Värdet är en absolut
sökväg till en privat JSON-fil med behörighet 0600 utanför Git.

| Fält | Innehåll |
| --- | --- |
| `signer` | Utfärdarens separata privata Ed25519-nyckel i PKCS#8 DER, standard-base64. Enbart pilot. |
| `anchor` | Beviskällans oberoende publika Ed25519-nyckel i SPKI DER, standard-base64. Får inte vara utfärdarens nyckel. |
| `evidenceSocket` | Absolut sökväg till den betrodda beviskällans lokala Unix-socket i en skyddad katalog. |
| `readers` | Lista med objekt som har unikt `audience`, granskat och unikt visningsnamn `name` samt separat slumphemlighet `secret` per läsare. Använd minst 32 slumpbyte i base64url utan utfyllnad. |

Vid byte av läsare eller nyckel stängs processen, berörda hemligheter ersätts
och nycklar distribueras separat. Kontrollera fingeravtrycken före omstart.
Byte av bevisankare gör gamla bevis oanvändbara. Piloten saknar HSM, säker
nyckelrotation under drift och oberoende rollseparation.

### Gränssnitt till beviskällan

Beviskällan ska själv ha granskat underlag och neka okända bindningar.
Den får aldrig signera frågor bara för att de kommer från Tjipp.
Tjipp skickar ett radavslutat JSON-objekt via `ipc_support.request`.
Svaret har `ok` satt till true och `result` med exakt `payload` och
`signature`, båda i standard-base64. Signaturen avser exakta avkodade
JSON-byte i UTF-8. Inga bilder eller dokumentnummer skickas i frågan.

Båda meddelandena har `type`, `origin`, `credentialId` och en ny `nonce`.
Det signerade svaret ska innehålla samtliga frågefält oförändrade samt
`level` (heltal 3 eller 4) och `validUntil` (Unixsekunder).

* Vid registrering har `tjipp-photo-proof-v1` också `readAt`, `identityDigest`
  och `portraitDigest`. De två SHA-256-värdena beräknas över verifierarens
  identitetsobjekt i kompakt nyckelsorterad JSON respektive originalbildens
  byte. Svaret innehåller även `identifiedAt` inom fem minuter från läsningen,
  `reference` (64 gemena hextecken) och styrkt `photoDate` i formatet
  ÅÅÅÅ-MM-DD. Pilotens gräns är femårsdagen enligt UTC, 28 februari för
  skottdagsbilder. Läsdag och passets utgångsdag ersätter aldrig bilddatum.
* Vid varje utlämning har `tjipp-credential-proof-v1` också `profileVersion`.
  Nivån måste avse den faktiskt utfärdade legitimationen på denna nyckel
  och version. Ett aktivt test-ID är inget sådant bevis.

## Prov och gränser

Från `verification/` med Python 3.12, OpenSSL, Node 24 och de låsta
beroendena körs följande prov.

```sh
python3 -m unittest -v test_meeting test_meeting_store
node --test meeting-reader/test.mjs
REQUIRE_JP2_WORKER=1 python3 -m unittest discover -s meeting-reader -p 'test_render.py' -v
```

Sista kommandot förutsätter Linux med Landlock ABI 3 och seccomp.
Det gäller läsarens valfria visning av JPEG 2000 i webbläsare som saknar
eget stöd. Först verifieras den signerade originalbilden. Sedan skapar en
isolerad process på kontrollantens dator en tillfällig PNG för visning.

Det lokala HTTPS-provet använder verkliga kryptografiska signaturer och
läsarens kod med tillfälliga nycklar. Intygskälla, pass, chip, App Attest,
ansiktskontroll och telefon simuleras. Före bruk krävs verkligt underlag
för datum och tillitsnivå, prov med fysisk telefon och kontrollantens enhet,
prövning av JPEG 2000, vidarebefordran och spärr i drift, beslut om
personuppgiftsbehandling samt oberoende granskning och releasebeslut.
