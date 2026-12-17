# Drift

Verifieraren, bildmodellerna och den lokala testtjänsten körs i Docker på
Linux x86_64. Det här är en testmiljö, inte publik e-id-utgivning.

## Publik beta

Images byggs i den [separata byggmiljön](build/README.md) och importeras utan
ombygge på betaservern. All programkod ligger i imagen; bara data och
konfiguration monteras utifrån.

Betan använder `beta-compose.yaml` och `continuity-compose.yaml`, App Attest i
produktionsläge och en fast publik HTTPS-adress. Se
[spärrtjänsten](continuity/README.md).

Testkonsolen, underskriftstestet och SAML- och OIDC-flödena är publika.
Identitetsuppgifter kräver en session som appen har godkänt. Labbrutter och
interna hälsokontroller blockeras i nginx. Ingressen provas med
`python3 deployment/test_beta_nginx.py` (Linux med nginx och OpenSSL).

Projektsidan ligger i `project-site/` ([publicering](project-site/HOSTING.md))
och betaserverns hjälpsida i `beta-site/`.

## Processer och nycklar i betan

| Process | UID:GID | Åtkomst |
|---|---|---|
| vault | 10005:20002 | Profilnyckeln i `vault/private` och egen socket. Inget register. |
| verifier | 10001:20002 | Register, konfiguration och nyckelsocket. Ingen nyckelfil. |
| bridge | 10001:20001 | Register och nyckelsocket. Äger federations- och aviseringssocket. |
| idp | 10002:20001 | Egen federationskonfiguration och socket. |
| sp | 10003:20001 | Egen federationskonfiguration och socket. |
| notice-exporter | 10004:20003 | Aviseringssocket och SQS. |

Ägare och rättigheter före start:

- `data`: 10001, 0700.
- `vault/private`: 10005:20002, 0700. `wallet.identity-key`: 0600.
- Socketkataloger: 2710. `vault/socket` 10005:20002, `ipc/federation`
  10001:20001, `ipc/notice` 10001:20003.

Nyckeltjänsten krypterar, dekrypterar och beräknar HMAC men lämnar aldrig ut
nyckeln. Använd alltid originalnyckeln vid flytt. Det här begränsar
processerna men är ingen HSM, och en värdadministratör kontrollerar allt.

## Klientadresser bakom nginx

Nginx skriver `X-OpenID-Client-IP` och ersätter klientens värde. Betans
`runtime.json` måste ha `"trustedProxy": "127.0.0.1"` och `"bind": "127.0.0.1"`.
Driftsätt runtime och nginx tillsammans. Adressen används bara för
trafikbegränsning, aldrig som identitetsbevis, och loggas inte.

## Lokal testmiljö

Kräver Docker med Compose, Python 3 och OpenSSL, minst 4 GB RAM, ditt
Apple-team-ID och ett kontrollerat CSCA-paket.

```sh
python3 deployment/setup.py --directory "$HOME/openid-pilot" --address 192.168.1.20 \
  --team DITTTEAMID --csca /privat/trusted-csca.pem --csca-crl /privat/csca.crl
export OPENID_DIRECTORY="$HOME/openid-pilot" OPENID_UID="$(id -u)" OPENID_GID="$(id -g)"
docker compose -f deployment/compose.yaml up --build -d
```

Installera `secrets/server.pem` som betrott certifikat på telefonen (gäller 30
dagar). Ange `https://192.168.1.20:8765` och koden i `secrets/pairing` i appen.
Öppna ingen routerport. Aktivera registreringen:

```sh
docker compose -f deployment/compose.yaml exec verifier \
  python wallet_cli.py --db /srv/openid/data/wallet.sqlite pending
docker compose -f deployment/compose.yaml exec verifier \
  python wallet_cli.py --db /srv/openid/data/wallet.sqlite activate CREDENTIAL_ID --decision REVIEW-001 --private-pilot-only
```

Testtjänsten finns på `http://localhost:8766`. SAML startas separat, se
[verifieraren](../verification/README.md#saml-inloggning-med-passets-identitet).

## Drift och kapacitet

`serve.py` kör Gunicorn med en worker och 16 trådar. Flera repliker stöds inte,
eftersom NFC-sessioner finns i processminnet. Värden måste stödja Landlock
ABI 3 och seccomp ([bildarbetare](../docs/drift/bildarbetare.md)).

- Högst ett native-anrop och åtta wallet-anrop samtidigt; övriga får 503.
- 10 anrop per sekund och klient, nyregistrering 10 per minut.
- Bildanalys har 45 sekunders tidsgräns. Modellhashar kontrolleras före laddning.
- SIGTERM låter pågående anrop avslutas inom 60 sekunder.
- Loggar innehåller route, status, tid och ibland en fast felkod. Aldrig
  personuppgifter.

`/health/live` och `/health/ready` kontrollerar process, databas och nyckel.
`/metrics` kräver kopplingskoden. Behåll `wallet.initialized` i datavolymen;
den hindrar att ett tomt register skapas om databasen försvinner.

Mät på den riktiga maskinen:

```sh
cd verification
.venv/bin/python runtime_smoke.py
.venv/bin/python load_runtime.py --requests 400 --concurrency 32 --output /tmp/openid-load.json
```

## Säkerhetskopiering och återställning

```sh
cd verification
.venv/bin/python recovery.py backup --db /privat/data/wallet.sqlite --destination /privat/backups/kopia-001
.venv/bin/python recovery.py restore --backup /privat/backups/kopia-001/wallet.sqlite \
  --destination /privat/aterstalld \
  --identity-key /separat/wallet.identity-key \
  --binding /privat/kopia-001.json --binding-sha256 "$RECOVERY_BINDING_SHA256" \
  --require-continuity \
  --erasure-ledger /separat/raderingsbeslut.json --erasure-ledger-sha256 "$ERASURE_LEDGER_SHA256"
```

Målkataloger ska ha läge 0700 och ägas av den som kör. Backupen innehåller
ingen profilnyckel. Förvara nyckeln separat.

Återställning kräver en [återställningsbindning](../docs/drift/aterstallningsbindning.md)
skapad med `recovery.py bind`. Den spärrar **alla** återställda nycklar, så
alla användare måste registrera sig igen. Använd `--require-continuity` för en
driftsatt tjänst. Kopiera aldrig in en gammal databasfil för hand. Prova
återställningen i en isolerad miljö innan den behövs.

## Kvar före publik drift

Flera instanser, HSM, rollseparation, automatisk nyckelrotation och gallring,
larm, kalibrerade modeller och extern granskning. Se [SECURITY.md](../SECURITY.md).

CSCA-paket med explicita EC-parametrar (till exempel Brainpool) läses med
Bouncy Castle, eftersom Javas standardparser kan avvisa dem.
