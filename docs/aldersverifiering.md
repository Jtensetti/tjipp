# Åldersverifiering (labb)

En separat verifierare kopplar en ålderspresentation till en registrerad
webbplats och lämnar ett engångsresultat med enbart `age_over_18: true` till
webbplatsens server. Det är labbkod, inte en EU-plånbok eller certifierad
åldersutfärdare, och den är inte kopplad till betans identitets-API.

## Roller

| Roll | Uppgift |
|---|---|
| Kund | Äger en eller flera registrerade webbplatser, var och en med egen API-nyckel och exakt HTTPS-origin. |
| Utfärdare | `age_issuance.py`. Binder innehavarsignatur, bevisnycklar och ålderspolicy. |
| Plånbok | Programvaruplånbok i labbet. Appen kan ännu inte ta emot eller visa mdoc-bevis. |
| Verifierare | Kontrollerar bevis, signaturer, utfärdartillit, tider och sessionsbindning. |
| Webbplatsens server | Startar kontrollen, binder den till sin session och förbrukar resultatet en gång. |

`age_gateway.py` har ingen koppling till identitetsdatabasen, SAML,
personnummer, passfoto eller appens nycklar.

Ett minimalt resultat betyder inte att presentationerna är olänkbara.
Återanvända nycklar, bevisidentifierare och nätmetadata kan koppla ihop dem.
Ett starkare integritetslöfte kräver engångsbevis eller ZKP och extern granskning.

## Ålderspolicy

`age_eligibility.eligible_over_18(profile, today=...)` tolkar MRZ:s tvåsiffriga
år som den yngsta möjliga födelsedagen. Bara om även den ger minst 18 år blir
svaret `True`. En person över 100 kan därför nekas. Passet måste vara giltigt,
och 29 februari räknas som 1 mars under icke-skottår. Personnummer eller
medskickade påståenden kan inte ändra resultatet.

## Utgivning

`age_issuance.AgeIssuance` läser den krypterade profilen ur den privata
SQLite-plånboken. Den har ingen HTTP-rutt och accepterar inte PostgreSQL.
Den kräver tre beroenden utan standardvärden: `evidence`, `attest` och `issue`.

| Steg | Villkor |
|---|---|
| Start | Aktiv nyckel, vuxenprofil, aktuellt evidensbeslut, 1–30 unika P-256-nycklar. |
| Challenge | Engångs, högst 60 sekunder, förbrukas även vid fel. |
| Reservation | Innehavaren och varje bevisnyckel signerar samma nyckellista, origin och challenge. Färsk attestering krävs. |
| Utgivning | Nycklarna är reserverade före signering. Giltighet högst fem minuter. Spärr och evidens kontrolleras igen. |

Reservationerna överlever omstart (högst 10 000). En återställd äldre databas
får inte användas för utgivning. Redan utgivna bevis gäller till sin korta
utgångstid även efter spärr. Utfärdaren ser kopplingen mellan identitet och
bevisnycklar.

`ios/PassportCapture/AgeProofKeys.swift` skapar engångsnycklar i Secure Enclave,
lagrade utan synkronisering. Komponenten hanterar bara nycklar; ingen
mdoc-verifiering, provider eller UI är aktiverad i appen.

EU-biblioteket `av-lib-ios-w3c-dc-api` (revision `14505c8`) har en tom
`validateConsistency`. Ett anrop till den räknas inte som kontroll, och
biblioteket används inte.

## mdoc och Digital Credentials API

`age_dc_backend.MdocDcBackend(signer_pem)` verifierar `org-iso-mdoc`
(ISO 18013-7 Annex C) med `@owf/mdoc` och HPKE.

```sh
cd verification/age_wallet
npm ci --ignore-scripts --omit=optional
npm test && npm run demo
```

Demon skapar en syntetisk utfärdare och presenterar ett bevis vardera för två
webbplatser. Ett tredje försök nekas.

- PEM-filen innehåller i förväg betrodda utfärdarcertifikat. Ingen CA-kedja,
  ingen EU-tillitslista och ingen ZKP.
- Bara `eu.europa.ec.av.1/age_over_18` utan lagringsavsikt accepteras.
- Signatur, digests, giltighet och enhetssignatur kontrolleras mot origin,
  nonce och transaktionens nyckel.
- `OneUseAgeWallet` håller högst 30 bevis i minnet, en nyckel per bevis.
  Beviset tas bort före presentation.
- Högst fyra arbetsprocesser och 64 transaktioner samtidigt.

## OpenID4VP

`age_backend.EuAgeVerifierBackend(base_url, issuer_chain, ca_file=...)` använder
EU:s verifierarmotor ([version](../THIRD_PARTY.md#externt-api-för-åldersverifiering)).
`issuer_chain` är ett förhandsbetrott PEM-underlag och skickas vid både start och
avläsning. Kör motorn i strikt läge:

```text
VERIFIER_ALWAYSACCEPTWALLETRESPONSE=false
VERIFIER_MDOC_REDIRECTURICLIENTIDINDEVICEAUTHHANDOVER=false
```

Exponera inte motorns `/ui` och `/utilities` publikt. Flödet använder
`direct_post.jwt`, färsk nonce och DCQL för bara `age_over_18`. DC API är
avstängt i denna adapter. Det är generisk OpenID4VP 1.0, inte EU-appens
`av://`-profil.

Plånboken ser den gemensamma verifieraren, inte den slutliga webbplatsen. Ett
kryptografiskt bundet samtycke till webbplatsen kräver ett annat
presentationsflöde.

Exempel på konfiguration:

```python
import os
from pathlib import Path
from age_backend import EuAgeVerifierBackend
from age_gateway import AgeGateway, Site, Sites
from age_http import AgeApplication

backend = EuAgeVerifierBackend("https://verifier.example", Path("/private/age/issuer-anchors.pem").read_text())
sites = Sites([
    Site("example-group", "example-video", "https://video.example", os.environ["AGE_VIDEO_API_KEY_SHA256"]),
    Site("example-group", "example-community", "https://community.example", os.environ["AGE_COMMUNITY_API_KEY_SHA256"]),
])
application = AgeApplication(AgeGateway(sites, backend), "age.internal.example")
```

API-nycklarna ska ha minst 256 bitars entropi; konfigurationen lagrar SHA-256.
Kör en process. Webbläsarhjälparen finns i `verification/static/age-presentation.mjs`.

## API för webbplatsens server

`age_http.AgeApplication` kräver POST, HTTPS, exakt Host, JSON och
`Authorization: Bearer <nyckel>`. Origin-huvud, query, Forwarded-huvuden,
okända fält och CORS nekas.

| Sökväg | Fält | Svar |
|---|---|---|
| `/age/start` | `siteId`, `origin`, `method` | `id`, hemlig `binding`, `expiresIn`, `presentation` |
| `/age/poll` | `siteId`, `id`, `binding` | `state` |
| `/age/complete` | `siteId`, `id`, `binding`, `credential` | Skickar DC API-svaret till verifieraren |
| `/age/consume` | `siteId`, `id`, `binding` | `{"age_over_18":true}` en gång |
| `/age/cancel` | `siteId`, `id`, `binding` | Avbryter, även efter verifiering |

Webbplatsen behåller API-nyckeln och `binding` på servern och binder dem till
användarens session. Bara ett lyckat `/age/consume` är ett beslut; vad
webbläsaren visar eller skickar räknas inte.

Tillstånden är `STARTING`, `PENDING`, `VERIFYING`, `VERIFIED`, `CONSUMED`,
`CANCELLED`, `EXPIRED`, `DENIED` och `FAILED`. Ett godkännande gäller högst
120 sekunder och kan förbrukas en gång. Spärrstatus kontrolleras inte vid
förbrukningen. Högst 256 sessioner (32 per webbplats) hålls i minnet och
försvinner vid omstart.

## Tester

```sh
cd verification
python3 -m unittest -v test_age_gateway test_age_http test_age_backend test_age_eligibility test_age_dc_backend test_age_issuance
node --test age-presentation-test.mjs
npm test --prefix age_wallet
```

`test_age_dc_backend` kör hela kedjan med riktig mdoc- och HPKE-verifiering,
men med samma bibliotek på båda sidor. Webbläsare, fysisk iPhone,
EU-tillitslista och ZKP är inte provade.

## Kvar

Utgivning kopplad till aktiv pass- och enhetsstatus, attesterade bevisnycklar,
en riktig plånbok i appen, utfärdartillit och prov mot en oberoende
implementation. En iOS-provider kräver Apples Identity Document
Provider-tillägg och entitlement
([Apple](https://developer.apple.com/documentation/identitydocumentservices/implenting-as-an-identity-document-provider)).
EU:s [referensapp](https://ageverification.dev/av-app-ios-wallet-ui/) kräver
iOS 26.2.

Källor: [OpenID4VP 1.0](https://openid.net/specs/openid-4-verifiable-presentations-1_0.html),
[EU:s verifierarguide](https://ageverification.dev/Getting%20started/developer_guide_verifier/),
[EU:s åldersprofil](https://docs.ageverification.dev/av-doc-technical-specification/docs/annexes/annex-A/annex-A-av-profile/).
