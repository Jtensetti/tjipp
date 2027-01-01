# Information och val före registrering

WSGI-flödet kräver en uttryckligen vald informationsfil för att öppna nya
registreringar. `newRegistrationsEnabled` är fortfarande `false` som standard.
Kontrollerna binder visad information och användarval till registreringen.
De avgör inte rättslig grund, giltigt samtycke eller om texterna är beslutade.

## Informationsfil

Ange `enrollmentPolicyFile` som absolut sökväg i den privata konfigurationen
för SQLite eller PostgreSQL-tjänsten med rollen `proofing`. Filen ska ägas av processens
användare eller root, vara högst 64 KiB, sakna grupp-/övrig åtkomst och ha en
hårdlänk. Symboliska länkar, dubbla JSON-fält och extra fält nekas. Start
med öppnad registrering utan giltig fil nekas. Efter policybyte krävs
kontrollerad omstart; pågående sessioner får börja om med den nya texten.

Se [utfärdande](utfardande.md) för inställningarna som gör alternativet
manuell granskning tillgängligt. Beskriv båda vägarna i informationen.
Ange att tre bilder tas även vid manuell granskning, vilka som får se dem,
hur länge de kan öppnas och när bilder och kopior rensas.

### Filens struktur

| Fält | Innehåll |
|---|---|
| `schema` | Heltalet `1`. |
| `decisionReference` | Referens till ansvarigs faktiska beslut; 8–96 ASCII-tecken, bokstäver/siffror, punkt, bindestreck eller understreck. Referensen är inte en attest. |
| `notice.version` | Versionsbeteckning med samma teckengräns. |
| `notice.controller`, `notice.contact` | Faktisk ansvarig och kontaktväg, högst 1 024 UTF-8-byte vardera. |
| `notice.locale` | `sv-SE`. |
| `notice.notBefore`, `notice.notAfter` | Heltal i Unix-sekunder, början inkluderad och slutet exkluderat. |
| `notice.terms` | Fullständig, beslutad villkorstext. |
| `notice.privacy` | Fullständig information om den faktiska behandlingen, mottagare, lagring, rättigheter och kontakt. |
| `notice.biometrics` | Vad den automatiska analysen omfattar och hur den manuella vägen skiljer sig från den. |
| `notice.withdrawal` | Hur återkallelse görs, följderna, kontakt vid förlorad enhet och gränsen mot spärr/radering. |

De fyra sista texterna har vardera gränsen 16 384 UTF-8-byte. Gränsen för
hela filen gäller också. Text renderas utan markup; osynliga riktningsbyten
nekas. Syntetiska provtexter finns bara i testerna. De får inte användas som
verkliga användarvillkor eller som ersättning för en saknad ansvarig.

## Tillstånd och bevis

| Övergång | Villkor och skrivning |
|---|---|
| Information → användarval | `/native/notice` returnerar exakta base64-kodade JSON-byte och SHA-256. Appen verifierar hashen och visar dessa texter. Användaren godkänner villkoren och väljer kontrollmetod innan formuläret öppnas. |
| Start → attestering | En tidsbegränsad registreringssession skapas. Verifieraren prövar App Attest på iPhone eller Androids nyckelattestering. |
| Attestering → accepterad information | `/native/consent` verifierar signerat underlag med session, nonce, aktuell textdigest, uttryckliga val, enhetsnyckel och kvitto-ID. Kvittot och exakt policy skrivs före passkontroll. Ny nonce utfärdas först efter commit. |
| Accept → chip → bilder | Samma enhetsnyckel krävs. Utgång, återkallelse och återställningsspärr kontrolleras före dokumentkontroll, chipsteg och bildbehandling. |
| Godkända kontroller → credential | Credential, profil och kvittobindning skrivs i samma transaktion. Kvittot får bindas en gång och högst 300 sekunder efter registrerat val. Med dokumentbaserat utfärdande blir ID:t aktivt direkt efter godkänd automatisk kontroll eller väntar på mänsklig granskning. Kvittots, informationstextens och CRL:ens giltighet kontrolleras igen före commit. |
| Återkallelse | `/native/withdraw` kräver en signatur från kvittots enhetsnyckel över åtgärd, exakt origin och kvitto. Upprepning är idempotent. Databasens ursprungliga val ändras inte; återkallelsetid tillkommer permanent. |

Båda metoderna kräver `policyDigest` och `termsAccepted: true`.
Automatisk kontroll kräver `biometricsAccepted: true` och utelämnat
`manualReview`. Manuell granskning kräver `biometricsAccepted: false`
och `manualReview: true`. Det senare valet kräver att servern anger `manualReviewAvailable: true`.
Motsägande eller ofullständiga val nekas.

En kvittorad före identitetskontrollen avser en enhetsnyckel. Den styrker
ännu ingen persons identitet. Kvittot innehåller signaturunderlag,
publik nyckel och användarens val. Passuppgifter, råbilder, IP-adress och
poäng läggs inte i kvittot. Underlaget är systemets registrering av ett verifierat
anrop, inte en oberoende Apple-/identitets-/juridisk attest eller ett bevis
på att människan förstått texten.

## Återkallelse och fel

På iPhone sparar appen kvittoreferensen i enhetens nyckelring **före** insändning.
Den markerar mottagande eller återkallelse som bekräftad först efter ett
matchande serversvar. Inställningar → Dina samtycken visar texten, erbjuder
export och separat återkallelse med Face ID, Touch ID eller enhetskod.
Mottagande med osäkert utfall visas som obekräftat; okänt kvitto eller
nätverksfel får inte visas som bekräftad återkallelse. Försök igen eller
använd ansvarigs kontaktväg. Appen behåller högst 32 kvitton per enhetsnyckel;
full kvittolagring stoppar insändning, utan att gamla kvitton skrivs över.

Återkallelsevägen är tillgänglig även med registreringspausen aktiverad och
efter serveromstart. Den kräver fortfarande fungerande server, databas,
ordinarie behörighetskontroller och ledig kapacitet. En redan pågående
analys kan hinna avslutas innan återkallelsen behandlas, men ett återkallat
kvitto får inte därefter skapa en credential. Bekräftad återkallelse av ett väntande manuellt ärende spärrar den
väntande nyckeln och tar bort granskningsbilderna ur registret. Ett
redan utfärdat ID kräver separat spärr.
Spärr, radering och rättighetsbegäran har separata flöden och bevarandegrunder.

Avbryt stänger lokal fångst och pågående chiputbyte. Det är inte samma sak
som en bekräftad, beständig återkallelse. Sessioner och oanvända acceptbevis
upphör att auktorisera registrering efter högst fem minuter. Ingressen kan
ta emot en anropskropp innan applikationen nekar den; kontrollerna innebär
inte att felaktiga klienter omöjligen kan sända byte till servern.

Servern kontrollerar även väntande sessioner var femte sekund utan ny
trafik och efter varje registreringsoperation. Utgångna sessioner tas bort;
chiputbyte har en separat 75-sekundersgräns och övrig session fem minuter.
Passprofil och porträtt avlänkas från sessionsregistret och eventuellt
chipbarn avslutas. Rensningen delar lås med registreringsoperationerna;
en pågående operation slutförs eller når sin tidsgräns innan dess minne kan
frigöras. En utgången session får inte återinföras av en långsam kontroll.
Normal workeravslutning stoppar rensningstråden och tömmer registret.

Detta begränsar referensernas livslängd i applikationen. Det garanterar inte
fysisk överskrivning av Python-byte, RAM, swap, dump, ingressbuffertar eller
operativsystemets kopior; dessa kräver separat driftkontroll.

## Databas och återställning

SQLite lägger till samtyckestabeller och gallringsjournal utan att fabricera kvitton för äldre ID:n.
PostgreSQL använder schema 7; uppgradering sker med `migrate-2-to-3.sql`,
`migrate-3-to-4.sql`, `migrate-4-to-5.sql`, `migrate-5-to-6.sql` och `migrate-6-to-7.sql`; ägarkontrollerad
migrering krävs innan den nya applikationen startas. Dokumentbaserat
utfärdande kräver dessutom [tillägget för schema 7](../../deployment/cluster/document-issuance.sql).
Enroller får infoga
kvittot men inte skriva om dess text eller bevis. PostgreSQL låser samma
kvittorad vid bindning och återkallelse; SQLite använder `BEGIN IMMEDIATE`.

Samtyckestabeller och gallringsjournal ingår i backup och [aktuellt arkivformat 5](arkivexport.md).
Återläsningens befintliga spärr av alla credentials och 24 timmars
registreringskarantän gäller även här. Gamla kvitton återöppnar därför inte
registrering från en gammal backup. En återställning kan dock förlora en
senare återkallelse i själva journalhistoriken; oberoende arkiv/replikering
och avstämning krävs för att återställa historiken korrekt.

[Separat kvittogallring](gallring-samtycken.md) har läsande förhandsvisning,
begränsade transaktioner och atomisk policyjournal. Ansvarig måste besluta
bevarandetid och rättslig grund för genomförda respektive avbrutna försök,
undantagna ärenden och kopiors livscykel. Automatisk schemaläggning,
driftsättning och faktisk gallring återstår. Befintliga testpersoners tidigare information och val måste
utredas separat; nya kvitton får inte bakdateras.

## Verifiering

`test_enrollment_policy`, `test_acceptance_journal` och
`test_enrollment_consent` provar textbindning, separata val, fel nyckel,
assertion, nonce, återspelning, utgång, omstart, återkallelse under analys,
atomisk bindning, samtidighet och SQLite-backup/arkiv. Apple-, pass- och
biometrikontroller är uttryckliga testdubblar där; kryptografiska gränser
har separata verifierartester. `test_cluster` provar riktiga PostgreSQL-
roller, migrering, samtidighet, backup och återställning i CI.
Appens tester provar manipulerade texter, val, utgång och formulärets spärr.
Fysisk iPhone, faktisk serverkonfiguration, information till deltagare och
ansvarigs beslut återstår före användning med verkliga uppgifter.

Beslutad radering och aktuell beslutsförteckning vid återställning beskrivs i [radering i rättighetsärende](radering-rattighetsarende.md). Skyddsreferenser och externa kopior kräver separat prövning.

## Gemensam svensk text för båda apparna

Använd följande stycken i registreringsinformationen efter kontroll mot den
valda driftmiljön och den beslutade gallringsrutinen. Beslut, kontaktväg,
fullständiga användarvillkor och information om övrig behandling ingår i
samma versionsbundna fil.

### Biometrisk identitetskontroll

Du tar tre bilder av ditt ansikte. Om du samtycker till automatisk
ansiktsanalys jämför Tjipp bilderna med fotot i din id-handling. Tjipp
kontrollerar också dina huvudrörelser och letar efter tecken på att
kameran visar en bild eller en inspelning. När alla kontroller godkänts
aktiveras ditt ID direkt. Om kontrollen misslyckas skickas bilderna
inte vidare till en granskare.

Du kan välja ”Fortsätt utan automatisk ansiktsanalys”. Du tar då
samma tre bilder med kameraknappen. En behörig handläggare jämför dem
med fotot från chipet. Ingen automatisk ansiktsanalys görs. Du får
vänta på beslutet innan ditt ID kan aktiveras.

Granskningsbilderna sparas krypterade. Handläggaren kan öppna ärendet
i högst 24 timmar och bara medan din id-handling är giltig. Bilderna
tas bort från granskningskön när ärendet avgörs eller avbryts. När
tiden löper ut stängs ärendet och bilderna tas bort vid nästa rensning.
Om du fortfarande vill skaffa ett ID behöver du då registrera dig igen.
För pass sparar Tjipp också en liten, separat profilbild. Den ingår
inte i granskningskön.

### Återkallelse

Under ”Dina samtycken” i Inställningar kan du återkalla ditt samtycke
till automatisk analys eller avbryta en väntande manuell granskning.
Kontrollera att du får en bekräftelse. Redan utförd behandling kan
inte göras ogjord. Ett ID som har aktiverats fortsätter att gälla
till och med id-handlingens sista giltighetsdag om du inte spärrar
det tidigare. Välj ”Spärra mitt ID” i Inställningar om du vill
sluta använda det. Om du har förlorat telefonen, använd kontaktvägen
som står i registreringsinformationen.

## Publika sidor för apparna

Bygg butikernas länkmål med samma aktuella informationsfil som
verifieraren. Ange en publik kontakt som hanterar support, spärrärenden och
begäran om radering. Kontrollera att villkoren, uppgifterna om mottagare
och lagringstiderna för olika sorters uppgifter stämmer med driften.

```sh
python3 deployment/mobile/store_pages.py "$ENROLLMENT_POLICY_FILE" .local/butik-001
python3 -m unittest discover -s deployment/mobile -p 'test_store_pages.py' -v
```

Skriptet skriver till en ny katalog och visar kontrollsumman för det
offentliga meddelandet. Det gör inga nätanrop. Jämför summan med
`digest` från `/native/notice`. Samma värde finns i HTML-fältet
`tjipp-notice-sha256`. Kontrollera de fyra sidorna i mobil och dator,
att supporten kan ta emot ärenden och att den fristående spärrsidan
är nåbar. Publicera bara de fyra HTML-filerna på samma sökväg i den
svenska webbmiljön. Policyfilen och den interna beslutsreferensen ska
stanna hos driftorganisationen.

| Fil | Användning |
|---|---|
| `support.html` | Hjälp, förlorad telefon och kontakt för App Store och Google Play |
| `integritet.html` | Integritetspolicy inklusive bildval och återkallelse |
| `villkor.html` | Villkor för registrering |
| `radering.html` | Begäran om radering utan tillgång till appen |

Kontrollera att alla adresser fungerar över HTTPS utan inloggning
innan de läggs in i butikerna. Vid policybyte behöver även sidorna
bytas. De är statiska och upphör inte att visas när policyn löper ut.
