# Kommunintegration och ombud

Mål och återstående acceptansprov finns i [#15](https://github.com/Jtensetti/folkidentitet/issues/15).
Publikt kontrakt, klient och plattformsanvisningar hör hemma i Folk-idP.

## HTTPS-prov med plånbok

Klona Folk-idP separat och installera befintliga låsta npm-beroenden i
`verification/age_wallet` med `npm ci --ignore-scripts --omit=optional`.
Kör sedan från `verification/`:

```sh
FOLK_IDP_PATH=/absolut/sokvag/till/Folk-idP python3 -m unittest -v test_delegation test_municipal_https
```

Provet använder den publika klienten mot en lokal TLS-server med `AgeApplication`,
`AgeGateway` och den riktiga mdoc/HPKE-verifieraren. Det går igenom alla fem
API-operationerna och nekar fel sajt, fel origin, återspelning, utgång och falskt
ålderspåstående. Ett okänt TLS-certifikat ska stoppa anslutningen före API-anropet.
Tillfälliga testnycklar raderas; loggar innehåller bara testnamn och utfall.

Utfärdare och innehavare är syntetiska programvarukomponenter som använder samma
mdoc-bibliotek. Provet täcker inte native iPhone, oberoende interoperabilitet,
OpenID4VCI, Mina ombud eller någon leverantörsgateway. Ingen ny tjänst startas
i pilotens eller produktionens driftkonfiguration.

## Intern ombudskontroll

`verification/delegation.py` är en policy med en obligatorisk, injicerad källa.
Den har ingen HTTP-rutt eller standardkälla som kan godkänna något.

Anropande server ska först verifiera personens inloggning och sedan skapa
`AuthenticatedPerson` med ett entydigt, namespacat subjekt, autentiseringstid
och sessionens utgång. Personnummer eller subjekt från browserns JSON får inte
bli en sådan identitet. Anonyma åldersbevis kan aldrig fylla denna roll.

`DelegationPolicy.decide(person, principal=..., permission=...)` gör en ny
källkontroll för varje åtgärd. `principal` är en entydig identifierare för den
företrädda parten. Policyn låser mottagande tjänst, tillåten källa och åtgärder.
Källadaptern får en engångsförfrågan som binder person, företrädd part, mottagare
och åtgärd. Den ska returnera `Evidence` först efter verifiering av källsvaret.

Policyn nekar felbindning, återanvända svar, inaktiva fullmakter, källfel,
framtida tider, utgång och för gamla kontroller. Identiteten måste fortfarande
vara giltig när källan svarat. Resultatet innehåller inga personuppgifter och
ska användas omedelbart för den begärda åtgärden; det är ingen återanvändbar token.
Åtgärd och beslut behöver bindas i den verkliga e-tjänstens transaktionshantering.

Källadaptern ansvarar för nätverkstimeout, verifierade signaturer och semantisk
mappning till `Evidence`. Den får inte bara kopiera begäran till ett svar med
`active=True`. Nuvarande tester använder en uttrycklig syntetisk källa.
`checked_at` ska vara den lokala tiden för den nya källkontrollen och
signaturverifieringen; använd inte en äldre tidsstämpel från ett cachelagrat svar.

Det manuella workflowet `Municipal integration` kör klient och server mot en
låst Folk-idP-revision och ingår även i den fullständiga assurance-kedjan.
Hela kedjan måste passera före merge enligt utvecklingsinstruktionen.

## Mina ombud: nästa adapter

Ansluten kommun/tredje man och dess tjänst behöver avtalad API-klient och
registrerade behörigheter. Tjipp kan inte själv tillskriva sig kommunens åtkomst.
Aktuellt underlag: API 2.1.2 och API-dokumentation 2.4, lästa 2026-11-13.

- Begär access token med `client_credentials` och avtalat scope.
- Interaktiv användning ska använda `user:self` eller `user:other` och signerad
  `X-Id-Token`. `user:any` är avsett för överenskommen maskinbearbetning.
- Skicka tjänstens fasta `X-Service-Name` och avgränsa sökningen till rätt
  fullmaktshavare, fullmaktsgivare, tredje man och behörighet.
- Verifiera signerade svarsobjekt med rätt tredje mans betrodda JWKS och
  föreskriven JSON-kanonisering. Acceptera inte en godtycklig nyckel-URL ur svaret.
- Kontrollera behörighet igen vid den faktiska åtgärden, även efter sparat utkast.

Svarsverifierare, tokenhantering, teståtkomst och riktig adapter återstår.
Den interna policyn är inte i sig en Mina ombud-integration.

Källor: [API](https://admin.minaombud.se/info/api),
[API-dokumentation](https://static.minaombud.se/dokument/Mina-ombud-API-dokumentation.pdf),
[Bolagsverkets exempel](https://github.com/bolagsverket/mina-ombud-samples),
[anslutning](https://admin.minaombud.se/info/anslut).
