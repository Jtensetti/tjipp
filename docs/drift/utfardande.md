# Utfärdande med pass eller nationellt id-kort

En ny registrering kan ge ett aktivt Tjipp direkt efter automatisk kontroll
eller efter en mänsklig granskning. I båda fallen krävs en attesterad enhet,
en giltig handling med verifierat chip och tre olika kamerabilder. Valet görs
före chipavläsningen och signeras med telefonens nyckel.

| Användarens val | Vad händer med bilderna? | Resultat |
|---|---|---|
| Automatisk jämförelse | Verifieraren jämför varje bild med chipets foto, bedömer liveness och kontrollerar huvudets vridning. | Godkänt ger `ACTIVE` i registreringstransaktionen. Underkänt ger inget ID och inget manuellt ärende. |
| Manuell granskning | En granskare får chipets foto och de tre kamerabilderna. Servern kör ingen ansiktsmodell, livenessmodell eller automatisk poängsättning av huvudets vridning på dem. | `PENDING_REVIEW` kan inte användas för legitimering. Ett godkänt beslut ger `ACTIVE`. Avslag eller återkallelse av det väntande ärendet ger `REVOKED`. |

Ett nytt ID gäller till och med handlingens sista giltighetsdag. `expiresAt`
är första ogiltiga sekunden, klockan 00.00 följande dag i `Europe/Stockholm`.
Vid den tidpunkten blir status `EXPIRED`. En spärr gäller omedelbart när
den har verkställts och är permanent. Spärra ett tidigare aktivt ID för
samma registerperson före ny utgivning. Äldre ID:n får ingen förlängning
när konfigurationen ändras.

## 1. Förbered verifieraren

Använd [serverkonfigurationen](../../deployment/README.md) eller
[klusterkonfigurationen](../../deployment/cluster/README.md) som grund.
Behåll de privata filerna utanför källträdet. Följande utdrag visar de
gemensamma fälten för registrering. Ersätt exempelsökvägarna med absoluta
sökvägar inne i den process som läser filerna.

```json
{
  "origin": "https://api.folkidentitet.se",
  "bundle": "se.openid.PassportCapture",
  "developmentAttestation": false,
  "publicEnrollment": true,
  "documentIssuance": true,
  "newRegistrationsEnabled": false,
  "cscaCrl": "/private/document-signers.crl",
  "enrollmentPolicyFile": "/private/enrollment.json",
  "androidPolicyFile": "/private/android/policy.json"
}
```

- `publicEnrollment` släpper in appens POST-anrop utan kopplingskod.
  `pairingFile` krävs fortfarande. Attestering, chipkontroll och signaturer gäller.
- `documentIssuance` aktiverar de två vägarna för utfärdande. Utelämnad
  flagga betyder `false`. Kontrollera korrekt Apple-team, produktionsattestering,
  betrodda CSCA-certifikat, giltig spärrlista för dokumentsignerare och
  [aktuell registreringsinformation](registreringsinformation.md).
  Kontrollen av signerarens spärrlista säger inget om en enskild handlings
  eventuella förlustanmälan.
- `newRegistrationsEnabled` styr om nya registreringar får börja. Håll
  flaggan avstängd under förberedelser. Vid öppning, sätt den till `true`
  på registreringstjänsten och starta om kontrollerat. Vid
  [registreringspaus](registreringspaus.md) fungerar befintliga ID:n,
  spärr och återkallelse av kvitton fortfarande. Hantera redan inskickade
  granskningsärenden separat.
- Kontrollera att systemets tidszonsdata omfattar `Europe/Stockholm`. Båda
  serverlägena behöver fungerande [bildarbetare](bildarbetare.md) och modeller
  vid uppstart även när en enskild användare väljer mänsklig granskning.

### SQLite

Använd `verification/serve.py`, en process och `"poseCheck": "enforce"`.
Ange `listenPort` mellan 1024 och 65535 på en lokal lyssningsadress bakom
HTTPS-ingressen. Utelämna `meetingConfigFile` vid publik registrering.
`python3 serve.py --config "$RUNTIME" --check` från `verification/` öppnar
registret och kan initiera tabeller. Kör därför mot avsett register med
exklusiv åtkomst. Den kontrollen prövar inte ett helt utfärdande.

**Beroende till separat spärr och avisering.** I SQLite med
`OPENID_CONTINUITY_CONFIG` kräver aktivering en tillåten extern spärrstatus
och en redan verifierad kontakt i `notice_contacts`. Den befintliga
[operatörsprocessen](avisering-och-sparr.md) binder kontakten först efter
registrering. Automatisk aktivering sker i samma transaktion som nyregistreringen
och kan då inte slutföras med den processen. Lös kontaktbindning och oberoende
spärr innan detta läge öppnas. Bevara registrets `.continuity-required`-markör
och åtkomstkontroller.

### PostgreSQL och OpenBao

1. Installera [grundschema 7](../../deployment/cluster/schema.sql) eller slutför
   uppgraderingen till det. Kör sedan [tillägget för utfärdande](../../deployment/cluster/document-issuance.sql)
   en gång med databasadministratörens behörighet. Tillägget skapar ett
   separat schema för bildärenden. Grundschemats versionsnummer förblir 7.
2. Ge det särskilda inloggningskontot för registrering rollen `openid_enroller`
   och uttrycklig körbehörighet till `openid.issue_document(text,text)`.
   Ge inte denna funktion till hela rollen. Kontrollera som tjänstekontot
   med `SELECT has_function_privilege('openid.issue_document(text,text)', 'EXECUTE')`.
   Svaret ska vara sant för utfärdaren och falskt för ordinarie plånboks-,
   granskar-, backup- och underhållskonton.
3. Kör `cluster_serve.py` med `role=proofing` och `workers=1` för `/native/*`.
   Posekontrollen är inbyggd. Fältet `poseCheck` får inte anges här.
   Fördela `/wallet/*` till `role=wallet` med samma `origin` och
   `publicEnrollment`. Utelämna övriga registreringsfält på dessa noder.
   Bevara Host och Origin genom ingressen.
4. Tilldela separata granskar- och beslutsroller. Kontot med
   `openid_requester` ska öppna bildärendet och lämna sitt beslutsförslag.
   En annan inloggning med `openid_approver` godkänner förslaget inom
   en timme och före ärendets slut. Ett öppnat databasärende innehåller
   krypterade bilder. Granskarens verktyg behöver även behörighet att
   dekryptera dem via OpenBao. Ge inga direkta tabellrättigheter till
   `tjipp_review.cases`. För avslag använder kontot som öppnat ärendet
   funktionen `openid.decline_review(text)`. Den spärrar den väntande nyckeln.
   För ett godkänt bildärende bestämmer handlingen giltigheten även om
   det äldre förslagsgränssnittet tar emot ett timantal.

## 2. Ställ in Android

Kontrollera [distributionscertifikaten](../../deployment/mobile/README.md)
och Googles [attesteringsrötter](android.md). Följande kommandon körs från
`verification/` med en privat målkatalog. Det första skapar en ny policy
när direktdistributionen och Google Play har olika certifikat.

```sh
python3 android_status.py init "$ANDROID_POLICY" --roots "$ATTESTATION_ROOTS" \
  --signing-sha256 "$APK_CERT_SHA256" --play-signing-sha256 "$PLAY_APP_CERT_SHA256" \
  --min-version 124
python3 android_status.py refresh "$ANDROID_POLICY"
```

Om distributionscertifikatet är gemensamt, utelämna `--play-signing-sha256`.
Använd Play App Signing-certifikatet från den installerade appen, aldrig
certifikatet för uppladdning. `124` är byggnumret för utgåva 1.0.0.
Välj miniminivå enligt utgivningsbeslutet. Schemalägg förnyelse innan
24 timmar har gått och larma vid fel. Montera katalogen så att atomiska
filbyten blir synliga. En för gammal lista stoppar nya Android-registreringar.

## 3. Kontrollera utfallet

1. Kontrollera i en avgränsad miljö att `/native/notice` erbjuder
   `manualReviewAvailable: true` och rätt textversion. Efter verifierad
   handling ska appen ta tre olika bilder i serverns ordning. Varje
   bild får vara högst 2 000 000 byte. Klienten får inte byta metod
   i `/native/finish`.
2. På den automatiska vägen krävs minst 0,5 i likhet och 0,8 i
   livenesspoäng på **varje** bild samt godkänd poseföljd. Gränserna
   behöver kalibreras med representativa prov. Verifiera både avslag
   och aktivering. Endast den automatiska vägen använder räknaren
   för högst fem analyser per handling och rullande dygn.
3. På den manuella vägen kan `checksPassed` vara sant samtidigt som
   `issuanceEnabled` är falskt och `poseCheck` är `NOT_PERFORMED`.
   Kontrollera att den väntande nyckeln saknar behörighet att legitimera
   sig. Jämför chipets porträtt med alla tre bilder och kontrollera att
   de visar de angivna riktningarna. Vid otillräckligt underlag, avslå
   ärendet och begär ny registrering. Använd en beslutsreferens utan
   namn, personnummer eller dokumentuppgifter.
4. Kontrollera aktuell status efter beslut, återkallelse, spärr och
   vid midnatt efter sista giltighetsdagen, både vinter- och sommartid.
   Använd alltid den aktuella statusen för åtkomst. `tjippIssued` anger
   att utfärdande skett och kan finnas kvar efter spärr eller utgång.
   Prova båda handlingstyperna på verkliga enheter. De automatiska
   testerna i `test_document_issuance` och `test_cluster` använder
   syntetiskt underlag.

## 4. Hantera bilder och rensa kön

Den manuella vägen kodar om chipfotot och tre kamerabilder i en
isolerad process. Varje JPEG har högst 1 280 pixlar på längsta sidan och
500 000 byte. Underlaget krypteras och binds till nyckeln och
profilversionen. Det lagras i `manual_reviews` i SQLite eller
`tjipp_review.cases` i PostgreSQL. Ett ärende kan öppnas fram till det
tidigaste av handlingens utgång och 24 timmar efter att det köades.

- Begränsa åtkomst till behöriga granskare. Logga inga bilder, koder
  eller råa anropskroppar. Hantera även temporära filer, webbläsarcache,
  utskrifter, kraschar och eventuell disksynkronisering på granskningsplatsen.
- Beslut, verkställd spärr och bekräftad återkallelse av väntande ärende
  tar bort bildraden i registret. **Tidsgränsen stoppar åtkomst men raderar
  inte raden av sig själv.** Kör regelbunden rensning och bevaka förseningar.
  En aktiv SQLite-utfärdare kör även automatisk rensning ungefär en gång
  per minut. Den separata driftrutinen behövs vid pausad registrering. I PostgreSQL
  kör `openid_maintenance` funktionen `SELECT openid.expire_manual_reviews()`.
  Varje körning hanterar högst 100 ärenden. Upprepa vid full omgång.
- Registerprofil, beslut och kvitton har egen livscykel. En liten
  profilbild sparas för pass. Nationella id-kort ger ingen profilbild.
  Återkallelse efter utfärdande spärrar inte ett aktivt ID. Följ
  [rutinerna för radering](radering-rattighetsarende.md) och
  [kvittogallring](gallring-samtycken.md).
- `recovery.py backup` rensar bilderna ur den färdiga SQLite-kopian.
  `cluster_recovery.py` tar inte med granskningstabellen i sin logiska
  export. Separata diskbilder, transaktionsloggar, fysiska säkerhetskopior
  och granskarens arbetsfiler behöver egna åtkomst- och gallringsregler.
  Återställning spärrar nycklarna och ger 24 timmars registreringskarantän.
  Kontrollera tillägget och rättigheterna på en återställd PostgreSQL-databas
  innan utfärdande åter öppnas.

## 5. Granskarens arbetsplats

Kör `review_cli.py` från `verification/` på en kontrollerad arbetsplats.
Bildvisning kräver Python med Tk, Pillow och projektets beroenden.
Använd personlig inloggning, låst skärm och avstängda skärminspelningar.
Exponera aldrig kommandot som en webbtjänst. Verktyget visar chipfotot
bredvid de tre kamerabilderna utan att skriva bildfiler. Det finns ingen
förvald åtgärd. Alla flikar ska besökas före godkännande. Stängning eller
fem minuter utan beslut lämnar ärendet i kön.

På en ensam SQLite-nod krävs behörighet till hela registret och dess
identitetsnyckel. Använd aldrig delade konton. Välj PostgreSQL och separata
behörigheter om granskaren endast ska ha tillgång till granskningskön.

```sh
python review_cli.py --sqlite "$REGISTRY" list
python review_cli.py --sqlite "$REGISTRY" review "$CREDENTIAL"
python review_cli.py --sqlite "$REGISTRY" expire
```

På PostgreSQL ska en separat OpenBao-nyckel finnas innan utfärdandet öppnas.
Skapa den en gång i rätt Transit-motor. Använd
[enroller.hcl](../../deployment/cluster/enroller.hcl) för utfärdaren och
[reviewer.hcl](../../deployment/cluster/reviewer.hcl) för en tidsbegränsad,
personlig granskarsession. Endast granskaren får dekryptera granskningsbilderna.
Granskartoken får ingen tillgång till profilnyckeln.

```sh
bao write transit/keys/openid-review type=aes256-gcm96 derived=true exportable=false
bao write transit/keys/openid-review/config auto_rotate_period=720h
bao policy write openid-reviewer deployment/cluster/reviewer.hcl
bao policy write openid-enroller deployment/cluster/enroller.hcl
```

På PostgreSQL använder granskaren sin personliga anslutningsfil med rollen
`openid_requester` samt åtkomst till rätt OpenBao-nyckel. Använd verifierad TLS.
Vid bifall skriver programmet ut förslagsnumret. Låt en annan behörig operatör
kontrollera beslutet och bekräfta det inom en timme. Ärendets egen tidsgräns
gäller hela tiden. Avslag gäller omedelbart för ett öppnat, väntande ärende.
Ingen annan aktiv legitimation ska spärras för att slutföra granskningen.

```sh
python review_cli.py --database-file "$REQUESTER" list
python review_cli.py --database-file "$REQUESTER" review "$CREDENTIAL" \
  --bao-address "$BAO_ADDR" --bao-token-file "$BAO_TOKEN_FILE" --bao-ca "$BAO_CA"
python cluster_operator.py --database-file "$APPROVER" approve "$PROPOSAL"
python review_cli.py --database-file "$MAINTENANCE" expire
```

Schemalägg respektive `expire` varje minut i den privata driftmiljön.
Övervaka felkod och antal rensade ärenden. Kör igen direkt vid 100.
Prova även ett öppet ärende som spärras från appen innan granskaren
fattar beslut. Inget godkännande ska då kunna genomföras.
