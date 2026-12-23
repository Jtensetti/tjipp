# Dokumentverifierare och register

Server för kontroll av pass och [svenska nationella id-kort](../docs/nationellt-id-kort.md),
ansiktsjämförelse, liveness och appens register.
[SAML](#saml-inloggning) och [OIDC](../docs/oidc-pilot.md)
använder samma godkännandeflöde. [Åldersverifieringen](../docs/aldersverifiering.md)
är ett separat labb utan åtkomst till identitetsregistret.

Nyregistrering är stängd om `newRegistrationsEnabled` inte är `true`
([registreringspaus](../docs/drift/registreringspaus.md)). Nyregistrering kräver
också en privat `enrollmentPolicyFile`
([registreringsinformation](../docs/drift/registreringsinformation.md)).
Spärrtjänst och kontaktbindning beskrivs i
[spärrtjänstens instruktion](../deployment/continuity/README.md).

## Kom igång (Linux x86_64)

[ID på plats](../docs/id-pa-plats.md) beskriver frivillig lagring av originalbild och [kontrollantens läsare](meeting-reader/README.md). Avstängt som standard; kräver `meetingConfigFile`.

Kräver Java 21, Python 3.12, Node 24 och ett CSCA-paket som du själv har hämtat
och kontrollerat. Certifikat i en uppladdad SOD används aldrig som tillitsankare.

```sh
cd prototype && ./mvnw -B -ntp clean verify && cd ../verification
python3.12 -m venv .venv
for f in requirements.lock rp-requirements.lock runtime-requirements.lock; do
  .venv/bin/pip install --require-hashes --only-binary=:all: -r $f
done
npm ci --ignore-scripts
.venv/bin/python download_models.py
.venv/bin/python server.py --csca /privat/trusted-csca.pem
```

`http://localhost:8765` är ett analysgränssnitt för SOD, DG1, DG2 och kamerabild.
Det registrerar ingen nyckel och gör inga externa anrop.

## Android

Samma server tar emot Android-appen när `androidPolicyFile` är satt. Kräver
samtyckespolicy, `cscaCrl` och skarp pose-kontroll. Appen `se.folkidentitet.tjipp`
registrerar med Androids hårdvarunyckelattestering och hamnar i `PENDING_REVIEW`
precis som iPhone; aktivering sker manuellt.

Policyfilen (läge 0600) innehåller `roots` (Googles attesteringsrötter, base64 DER),
`signingSha256` (releasecertifikatets SHA-256), `minVersion`, `revokedSerials` och
`statusExpiresAt`. Förnya spärrlistan dagligen; servern läser om filen när den ändras
och nekar Android-registrering när ögonblicksbilden gått ut:

```sh
.venv/bin/python android_status.py /privat/android-policy.json
```

Driftsättning: [docs/drift/android.md](../docs/drift/android.md).

`android_interop.py` kör appens protokollkod mot servern på datorns JVM.
Kamera, Keystore och NFC måste provas på telefon.

## Registrering från appen

Paketerad drift beskrivs i [deployment](../deployment/README.md). För ett lokalt
prov med telefon:

```sh
mkdir -m 700 /privat/openid-pilot
.venv/bin/python server.py \
  --native --team DITTTEAMID --bundle se.openid.PassportCapture \
  --development-attestation \
  --bind 192.168.1.20 --origin https://192.168.1.20:8765 \
  --tls-cert /privat/server.pem --tls-key /privat/server-key.pem \
  --csca /privat/trusted-csca.pem --csca-crl /privat/csca.crl \
  --wallet-db /privat/openid-pilot/wallet.sqlite \
  --federation-socket /privat/openid-pilot/federation.sock
```

Telefonen måste lita på certifikatet. Ange adress och kopplingskod i appen;
koden byts vid omstart. Utan `--development-attestation` krävs Apples
produktionsmiljö för App Attest.

Servern kontrollerar App Attest (kedja, app-ID, räknare, signerade bytes) före
pass- och bildanalys. Registreringsvalet signeras dessutom med telefonens
Secure Enclave-nyckel. En fångstsession gäller fem minuter, förbrukas även vid
fel och försvinner vid omstart. Högst 16 väntar samtidigt.

Bildanalys och miniatyrer körs i separata processer med tids-, minnes- och
åtkomstgränser (Landlock ABI 3). Se [bildarbetare](../docs/drift/bildarbetare.md).

### Chipkontroll

Appen skickar SOD, DG1, DG2 och DG14. Servern verifierar kedjan och hasharna
och kör sedan PACE och Chip Authentication via en separat JMRTD-process.
Telefonen vidarebefordrar bara kommandon. Sessionsnycklarna stannar på servern,
och en ny MAC-skyddad läsning av DG14 bekräftar CA.

- PACE v2 ECDH-GM/AES (kurvor 12–18) och CA v1 ECDH/AES (minst 256 bitar).
  BAC, CA v2, DH och 3DES avvisas. Ingen nedgradering.
- Högst fyra chipprocesser, 75 sekunder och 128 kommandon per process.

Det visar att chipets nyckel används i sessionen, men inte att handlingen ligger
vid telefonen och inte varifrån kamerabilden kommer.

### Bildkontroll

| Del | Kontroll |
|---|---|
| Id-handling | Bouncy Castle CMS, PKIX DSC→CSCA, DG1/DG2/DG14-hashar. TD3 eller svenskt TD1, ett porträtt, giltigt högst 20 år framåt. |
| Ansikte | YuNet och SFace 1:1. Exakt ett tillräckligt stort ansikte. |
| Liveness | MiniFASNet V2 och V1SE på CPU. |
| Pose | Tre bilder i slumpad ordning. Servern mäter vridningen själv (`face.pose_ratio`). |

Gränserna är ansiktslikhet ≥0,5 och PAD ≥0,8 för alla tre bilder. De är inte
kalibrerade. `"poseCheck": "log"` loggar posekontrollen utan att stoppa;
standard är `enforce`.

Högst fem analyser per handling och rullande dygn, räknat före analysen och även
över omstart. Råa poäng skickas aldrig till appen. `issuanceEnabled` är alltid
`false`.

Bilder större än 480 pixlar detekteras i både originalstorlek och förminskad
storlek. Endast JPEG och JPEG 2000 tas emot, högst 2 MB och 4096 pixlar per sida
(`image_input.py`).

Vid fel loggar biometriarbetaren en stegkod och en orsakskod, aldrig bilder,
poäng eller identifierare.

### Spärrade dokumentsignerare

Registrering kräver `CHECKED_CRL` och en ännu giltig `revocationValidUntil`.
Kravet kontrolleras före chipet, före bildanalysen och i databastransaktionen.
Går giltigheten ut under arbetet rullas registreringen tillbaka.

Kontrollen avser certifikatet som signerade handlingen. En individuell
kontroll av handlingens spärrstatus hos Polisen är en separat åtgärd.

Ange `cscaCrl` i konfigurationen (eller `--csca-crl`). Utan lista går tjänsten
att starta för befintliga användare, men ingen ny identitet kan registreras.
Listan måste vara komplett, direkt utfärdad av en provisionerad CSCA och gälla
nu. Polisen publicerar `http://cert.polisen.se/CSCA/SWE.crl`; tilliten kommer
från signaturkontrollen, inte transporten.

Byt lista med `crl_maintenance.py`. Stoppa registreringsprocessen först.

```sh
python3 crl_maintenance.py install --jar ../prototype/target/isolated-eid-lab.jar \
  --trust /privat/trusted-csca.pem --candidate /privat/kandidat.crl --destination /privat/csca.crl
python3 crl_maintenance.py check --jar ../prototype/target/isolated-eid-lab.jar \
  --trust /privat/trusted-csca.pem --destination /privat/csca.crl
```

Första installationen kräver `--initialize`. Verktyget nekar äldre listor och
borttagna utfärdare. Slutkod 0 är OK, 2 avvisad eller fel, 3 att listan går ut
inom 72 timmar (`--warn-before`). Hämtning och larm är inte automatiserade.

## Register

Registret sparar publik nyckel, status och händelser okrypterat. Namn,
MRZ-födelsedatum, nationalitet, utfärdarland och giltighet krypteras.
Passprofiler har även ett förminskat foto. För nationella id-kort sparas
ingen chipbild. Svenskt personnummer ur signerad DG1 kan ingå i den
krypterade profilen. Bara särskilt angivna testtjänster i Sweden Connects
sandlåda kan få det tolvsiffriga numret. Dokumentnumret ingår bara i en
HMAC för att känna igen samma handling. Rå chipdata, kamerabilder och
ansiktsmallar sparas inte.

Aktivering av en ny nyckel för samma handling spärrar äldre nycklar. En annan handling
med samma namn och födelsedatum slås inte ihop. Byte av handling kräver
[registerbindning](../docs/drift/registerbindning.md) (`registry_binding.py`),
som saknar registerleverantör.

| Tillstånd | Övergång |
|---|---|
| `PENDING_REVIEW` | Operatörsbeslut inom 24 timmar → `ACTIVE`. |
| `ACTIVE` | Giltighetstiden passerar → `EXPIRED`. |
| Alla | Signerad spärr eller operatörsspärr → `REVOKED`. |
| `REVOKED`, `EXPIRED` | Ny registrering krävs. |

```sh
.venv/bin/python wallet_cli.py --db /privat/openid-pilot/wallet.sqlite pending
.venv/bin/python wallet_cli.py --db /privat/openid-pilot/wallet.sqlite activate CREDENTIAL_ID --decision REVIEW-001 --private-pilot-only
.venv/bin/python wallet_cli.py --db /privat/openid-pilot/wallet.sqlite revoke CREDENTIAL_ID
```

Giltigheten är 24 timmar, högst 72. Beslutsreferensen får inte innehålla
personuppgifter. Spärr stoppar även godkända men ännu inte använda inloggningar.

### Nycklar och backup

Katalog och fil kräver 0700 och 0600. Profilnyckeln ligger i
`wallet.identity-key` i labbet och i en separat nyckelprocess i betan. Ingen HSM
finns, och en behörig registerprocess kan begära dekryptering.

Kopiera aldrig tillbaka en gammal databasfil; det kan återaktivera en spärrad
nyckel. Använd `recovery.py restore`. Den spärrar alla återställda nycklar och
stänger registreringen i 24 timmar. Den kräver en
[återställningsbindning](../docs/drift/aterstallningsbindning.md) och, för en
driftsatt tjänst, `--require-continuity`.

Se också [SQLite-gallring](../docs/drift/gallring-sqlite.md),
[arkivexport](../docs/drift/arkivexport.md),
[radering](../docs/drift/radering-rattighetsarende.md) och
[gallring av kvitton](../docs/drift/gallring-samtycken.md).

## SAML-inloggning

Starta verifieraren med `--federation-socket`. Skapa testnycklar en gång och
starta sedan IdP och tjänst i varsin terminal, med samma OS-konto:

```sh
java -jar prototype/target/isolated-eid-lab.jar phone-init /privat/openid-federation
java -jar prototype/target/isolated-eid-lab.jar phone-idp /privat/openid-federation /privat/openid-pilot/federation.sock
java -jar prototype/target/isolated-eid-lab.jar phone-sp /privat/openid-federation /privat/openid-pilot/federation.sock
```

Lita på `tls.crt` i webbläsaren, öppna `https://localhost:8444` och välj
**Logga in med openID**. Skanna QR-koden och godkänn i appen.

- Sweden Connect 1.0.3 validerar begäran och skapar ett signerat, krypterat svar.
- Kontexten är `https://idp.folkidentitet.se/ns/loa/passport-native/v1`, utan
  LoA3-anspråk.
- Attribut: namn, MRZ-födelsedatum, eventuellt passfoto, tjänstesubjekt,
  credentialreferens och profilversion. Inte passnummer eller nationalitet.
- QR-koden innehåller bara begärans ID. Begäran gäller 120 sekunder,
  sessionen högst fem minuter. Varje skyddad läsning kontrollerar spärr och
  nyckel.
- Bryggan är en Unix-socket (0600) utan aktiveringsoperation. Exponera den
  aldrig över TCP.

Testnycklarna gäller 30 dagar. Ingen extern federation ansluts.

### Testkonsol och underskrift

`https://localhost:8444/test` skickar signerade AuthnRequests och kontrollerar
svaren:

| Fall | Förväntat |
|---|---|
| Grundinloggning | Lyckat, färsk AuthnInstant, återspelning avvisas |
| IsPassive, LoA3 | `NoPassive`, `NoAuthnContext`, ingen assertion |
| Avbryt eller neka | `Responder` + cancel-status |
| Krypterat SignMessage | Digest för exakt texten, SAD, PAdES-B-B-PDF |
| HTML med MustShow, SAD utan text | Fel, ingenting signeras |
| Säkerhetskod | Kodnivåns kontext i svar och SAD |

**Säkerhetskod.** Tjänsten begär
`https://idp.folkidentitet.se/ns/loa/passport-native-pin/v1` för stora
åtaganden. Användaren anger då en sexsiffrig kod utöver Face ID. Koden
kontrolleras av registret som HMAC, och fem fel i rad låser den permanent.
Svaga koder avvisas. Koden skyddar mot den som kan telefonens lösenkod, men inte
mot den som kör egen kod i appen.

**Underskrift** (`/sign`) skapar en PDF signerad med en test-CA som ingen litar på.
Klusterläget stöder ännu inte underskrift.

### Enkel testtjänst

`relying_party.py --db /privat/openid-pilot/wallet.sqlite` startar en lokal
tjänst på `http://localhost:8766` utan SAML. Den binder bara `127.0.0.1` och är
endast för lokala prov.

## Utvärdera biometriska trösklar

`evaluate_biometrics.py` läser en privat CSV (läge 0600) med
`sample,subject,partition,kind,score`. `partition` är `calibration` eller
`evaluation`, och samma person får inte finnas i båda. `kind` är `genuine`,
`impostor`, `bona_fide` eller `attack`.

```sh
python evaluate_biometrics.py --scores /privat/holdout.csv --face-threshold 0.5 --pad-threshold 0.9
```

Resultatet ger FMR, FNMR, APCER och BPCER med 95 % Wilson-intervall. Välj
trösklar på kalibreringsdata och lås dem innan utvärderingsdata används.

## Tester

Fixturer och nycklar skapas vid körning. Inga riktiga pass används i CI.

```sh
cd prototype
./mvnw -B -ntp clean verify -Dproofing.fixtureDirectory=/tmp/openid-proofing-fixtures
npm ci --ignore-scripts && npx --no-install playwright install chromium --only-shell
cd ../verification
export PROOFING_FIXTURES=/tmp/openid-proofing-fixtures PROOFING_JAVA="$JAVA_HOME/bin/java" PROOFING_PYTHON="$PWD/.venv/bin/python"
.venv/bin/python -m unittest -v test_verification test_biometric_diagnostics test_native test_chip test_wallet test_relying_party test_identity test_federation_concurrency test_registry_binding test_runtime test_crypto_runtime
node --test test-attest.mjs
node browser-test.cjs && node rp-browser-test.cjs && node federation-browser-test.cjs
```

SAML-webbtestet kör verifierare, IdP och tjänst i separata processer, även mot
PostgreSQL och OpenBao (`OPENID_TEST_POSTGRES`, `OPENID_TEST_BAO`; peka aldrig
på en driftdatabas). NFC, kamera, App Attest och biometriska poäng är
testdubblar. Testerna bevisar integrationen, inte fysisk personkontroll.

## Begränsningar

- Trösklarna för ansikte och liveness är inte kalibrerade. Masker, bildinjektion
  och NFC-relä är inte provade (ISO/IEC 30107-3, CEN/TS 18099).
- Ingen registeranslutning, ingen HSM och ingen rollseparation för operatören.
- Hämtning av spärrlistor och larm är inte automatiserade.

PostgreSQL-läget beskrivs i [klusterdrift](../deployment/cluster/README.md).
Versioner och licenser finns i [THIRD_PARTY.md](THIRD_PARTY.md).
