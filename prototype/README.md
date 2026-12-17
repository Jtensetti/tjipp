# SAML- och WebAuthn-labb

Java-processen innehåller två saker:

- **phone-idp och phone-sp**: IdP och testtjänst för appens passbaserade flöde,
  med testkonsol (`/test`) och underskrift (`/sign`, SignMessage, SAD och
  PAdES). Se [verifieraren](../verification/README.md#saml-inloggning-med-passets-identitet)
  och [PDF-underskrift](../docs/pdf-underskrift.md).
- **Ett äldre labb** med simulerad identitet och WebAuthn-nyckel i webbläsaren,
  beskrivet nedan.

## WebAuthn-labbet

Kräver JDK 21, Linux och en webbläsare med passkey eller FIDO2-nyckel.

```sh
./scripts/lab.sh build
java -jar target/isolated-eid-lab.jar init .local/web-test
java -jar target/isolated-eid-lab.jar start-web .local/web-test
```

1. Lita på `.local/web-test/tls.crt` i en separat webbläsarprofil.
2. Öppna `https://localhost:8443/wallet/` och registrera testnyckeln. Använd
   `localhost`, inte en IP-adress.
3. Öppna `https://localhost:8444/`, starta testinloggning och godkänn. `/me`
   visar `SYNTHETIC-alice`.
4. Prova utloggning och spärr. Spärr stoppar även aktiva sessioner.

I Chromium kan tilliten begränsas till labbcertifikatets nyckel:

```sh
LAB_SPKI=$(openssl x509 -in .local/web-test/tls.crt -pubkey -noout | openssl pkey -pubin -outform DER | openssl dgst -sha256 -binary | openssl base64 -A)
chromium --user-data-dir="$PWD/.local/web-browser" --ignore-certificate-errors-spki-list="$LAB_SPKI" https://localhost:8443/wallet/
```

Testplånboken kan även skriva under ett syntetiskt dokument (ZIP med text,
CMS-signatur och testcertifikat). Se [prövningsunderlaget](../docs/provningsunderlag.md).

Det äldsta läget, `./scripts/lab.sh init && ./scripts/lab.sh start`, simulerar
även godkännandet och använder `https://127.0.0.1:8443` och `:8444`.

## Protokoll

| Del | Utförande |
|---|---|
| IdP | Sweden Connect Spring Authentication Server 1.0.3 |
| SP | Sweden Connect/OpenSAML, adapter från Test Client 1.0.19 |
| SAML | Signerad AuthnRequest (Redirect); signerad Response och signerad, krypterad Assertion (POST) |
| Profil | `https://idp.folkidentitet.se/ns/loa/lab-simulated` |
| WebAuthn | Yubico 2.10.1, ES256/RS256, användarverifiering, attestering `none` |
| Tider | Begäran 60 s, Assertion 30 s, ±5 s klockavvikelse, session högst 5 min, ingen SSO |

## Register och administration

`registry.sqlite` (WAL, `synchronous=FULL`, katalog 0700) innehåller
testidentiteter, publika nycklar, spärrar och händelser. Stoppa labbet före
administrativa kommandon:

```sh
java -jar target/isolated-eid-lab.jar revoke .local TEST-CREDENTIAL-alice
java -jar target/isolated-eid-lab.jar audit .local
java -jar target/isolated-eid-lab.jar backup .local .local-backups/before-test.sqlite
java -jar target/isolated-eid-lab.jar restore .local-backups/before-test.sqlite .local-restored
```

Återställning spärrar alla credentials. `report` räknar SAML-utfall per månad
utan personuppgifter.

## Tester och beroenden

```sh
./mvnw -B -ntp clean verify dependency:list -DoutputAbsoluteArtifactFilename=true -DoutputFile=target/dependencies.txt
python3 scripts/dependencies.py
python3 scripts/smoke.py
python3 scripts/recovery-smoke.py
npm ci --ignore-scripts && npx --no-install playwright install chromium --only-shell
npm run test:browser
```

`dependencies.lock.json` låser version och SHA-256 för varje JAR. Efter en
granskad beroendeändring:

```sh
./mvnw -B -ntp dependency:list -DoutputAbsoluteArtifactFilename=true -DoutputFile=target/dependencies.txt
python3 scripts/dependencies.py --write
./mvnw -B -ntp org.cyclonedx:cyclonedx-maven-plugin:2.9.1:makeBom
```

## Begränsningar

IdP och SP körs i samma JVM på loopback. Exponera inte labbet via tunnel eller
proxy. Ingen verklig personkontroll, ingen HSM, ingen distribuerad lagring.
SAML-valideringens svarsfönster beskrivs i
[THIRD_PARTY.md](../THIRD_PARTY.md#anpassad-källkod).
