# Klusterdrift med PostgreSQL och OpenBao

`cluster_serve.py` kör autentisering i flera processer eller instanser mot
PostgreSQL och OpenBao Transit. Registrering körs i en separat instans med en
process. SQLite-läget finns kvar för lokal pilot och migreras inte hit.

CI bygger imagen, provar integrationen och skannar Debianpaketen med Trivy
([bygginstruktionen](../build/README.md)). PostgreSQL- och OpenBao-tjänsternas
egna paket och värdarna omfattas inte.

## Förutsättningar

- PostgreSQL 18.6 med en ny dedikerad databas. Skrivningar och beslut går
  alltid till primären. Synkron replikering krävs för att bekräftade spärrar
  inte ska gå förlorade vid failover.
- OpenBao 2.7.1 med TLS. `bao.hcl` beskriver en nod; redundant drift kräver
  ett Raft-kluster i separata felzoner. Stäng av swap.
- Python 3.12 och Node 24.22.1, eller den låsta containern.
- Verifierad TLS till databas och OpenBao. Hemliga filer 0600 i katalog 0700.
- Databasen använder SCRAM-SHA-256. GSS, MD5 och lösenordslös inloggning nekas.

## Roller

Kör `schema.sql` en gång som databasägare med `CREATEROLE` (och `CREATEDB` för
återställning). Superuser behövs inte. Skapa separata inloggningskonton:

| Roll | Får |
|---|---|
| `openid_enroller` | Registrera nyckel och krypterad profil (väntande) |
| `openid_wallet` | Signerade operationer, förfrågningar och spärr |
| `openid_requester` | Föreslå aktivering med beslutsreferens |
| `openid_approver` | Godkänna någon annans förslag |
| `openid_revoker` | Spärra en nyckel, eller hela registret efter återställning |
| `openid_maintenance` | Omkryptera profiler och gallra |
| `openid_auditor` | Läsa operatörshändelser och förslag |
| `openid_backup` | Läsa tabeller för backup |

Ge aldrig applikations- eller operatörskonton medlemskap i ägarrollen.

Aktivering kräver två olika inloggningar. Förslaget gäller en timme,
registreringen får vara högst ett dygn gammal och passet måste vara giltigt.
Giltigheten är högst 72 timmar. Två databaskonton visar att två konton har
agerat, inte att två personer har granskat identiteten.

| Övergång | Villkor |
|---|---|
| Ny → `PENDING_REVIEW` | Registreringsrollen skriver profil och nyckel |
| `PENDING_REVIEW` → `ACTIVE` | Två olika operatörer, färskt förslag, giltigt pass |
| → `REVOKED` | Spärr; väntande godkännanden annulleras |
| `ACTIVE` → `EXPIRED` | Kontrolleras vid varje användning |
| Nyckelbyte | Gamla nycklar spärras i samma transaktion |

```sh
python cluster_operator.py --database-file /private/requester-db request CREDENTIAL_ID REVIEW_REFERENCE
python cluster_operator.py --database-file /private/approver-db approve PROPOSAL_ID
python cluster_operator.py --database-file /private/revoker-db revoke CREDENTIAL_ID
```

## OpenBao

Initiera enligt er nyckelceremoni. Unseal-delar och administratörsåtkomst ska
ligga hos andra än driften. Använd audit med maskering, aldrig `log_raw`.

```sh
bao secrets enable transit
bao write transit/keys/openid-profile type=aes256-gcm96 derived=true exportable=false
bao write transit/keys/openid-profile/config auto_rotate_period=720h
bao write transit/keys/openid-index type=hmac key_size=32 exportable=false
for p in enroller wallet maintenance backup recovery; do
  bao policy write openid-$p deployment/cluster/$p.hcl
done
```

Vid dokumentutfärdande ska även den separata granskningsnyckeln och
[granskarens policy](reviewer.hcl) skapas enligt
[anvisningarna för utfärdande](../../docs/drift/utfardande.md).
Ge varje tjänst en egen kortlivad token utan `default`-policy. Tokenfilen läses
om vid varje anrop.

Profilnyckeln roteras var 30:e dag och omkrypteras med `rewrap`; underhållet
kan inte dekryptera. Indexnyckeln roteras inte, eftersom indexet inte kan
återskapas utan passnumret. Radera inga gamla nyckelversioner medan backuper
som behöver dem finns kvar. OpenBao är programvaruskydd, inte HSM.

## Start

Installera `verification/cluster-requirements.lock` och
`runtime-requirements.lock` med `--require-hashes --only-binary=:all:`. Utgå
från `wallet.example.json`. Databasfilen innehåller en libpq-sträng med
`sslmode=verify-full` och `sslrootcert`.

```sh
cd verification && .venv/bin/python cluster_serve.py --config /srv/openid/runtime.json
```

eller

```sh
docker build -f deployment/cluster/Dockerfile -t openid-wallet .
docker run --read-only --cap-drop ALL --security-opt no-new-privileges \
  --pids-limit 128 --memory 512m --cpus 2 --network host \
  --tmpfs /tmp:size=32m,mode=1777 -v /srv/openid:/srv/openid:ro openid-wallet
```

Containeranvändaren är 10001. Två workers ger högst 16 databasanslutningar per
instans. Lastbalansera `/wallet/*` och skicka `/native/*` till
registreringsinstansen. Behåll Host och Origin och skicka inga Forwarded-headers.

Registreringsinstansen har `role: proofing`, `workers: 1`, enroller-konton,
`team`, `bundle`, `developmentAttestation`, `csca`, `jar` och `cscaCrl`
([spärrkontroll](../../verification/README.md#spärrade-dokumentsignerare)).
Den kräver verifierarens fulla installation med modeller och Java.

### SAML-brygga

`cluster_bridge.py --config /srv/openid/federation.json` körs bredvid Java-IdP:n
med ett eget wallet-konto, `origin`, `socket` (i katalog 0700) och `audience`.
Flera IdP-instanser kan ha var sin brygga mot samma register. Underskrift
stöds inte ännu i klusterläget.

## Underhåll och övervakning

```sh
python maintenance.py --config /srv/openid/maintenance.json --profile-days 7 --event-days 1827
```

Värdena är exempel. Händelser och beslut gallras tidigast 1 827 dagar efter
senaste händelse och credentialens utgång; databasen kontrollerar det.
Underhållet hanterar högst 100 profiler och 100 rader per tabell och körning.
Underskriftstext gallras inte av det generella underhållet. Övervaka
`maintenance_runs.completed_at`.

`/health/live` och `/health/ready` kontrollerar process, schema och
nyckeltjänst. `/metrics` kräver en bearer-token. `monitor.py` körs varje minut
från en annan värd och skickar `UNAVAILABLE` och `RECOVERED` till en webhook.

[Arkivexport](../../docs/drift/arkivexport.md) använder `openid_auditor` med
`archive-access.sql`, utan tillgång till profiler eller hemligheter.

## Backup och återställning

```sh
python cluster_recovery.py backup --database-file /private/backup-db --destination /private/backups/register-20261020
bao operator raft snapshot save /private/key-backups/bao-20261020.snap
```

Registerbackupen innehåller krypterade profiler, publika nycklar och händelser,
men inga nycklar eller lösenord. Den är högst 10 GiB och kontrolleras med
SHA-256, men kontrollsummorna bevisar inte avsändaren, så katalogen måste
skyddas. OpenBao-snapshoten innehåller policyer och tokens; återkalla
återställda tjänsteuppgifter före trafik. Kör aldrig `snapshot restore -force`
mot en aktiv tjänst.

```sh
python cluster_recovery.py restore --admin-file /private/restore-admin-db \
  --backup /private/backups/register-20261020 \
  --target openid_restore_20261020 --key-config /private/recovery-key.json \
  --erasure-ledger /separate/erasure-ledger.json --erasure-ledger-sha256 "$ERASURE_LEDGER_SHA256"
```

Återställningen skapar en ny databas, spärrar alla nycklar och kontrollerar att
varje profil kan dekrypteras. Resultatet `QUARANTINED` betyder att databasen är
stängd. Administratören kontrollerar spärrarna, roterar tjänsteuppgifter och
öppnar anslutningen. Ny registrering är stängd i minst 24 timmar, och alla
användare måste registrera sig igen.

## Schemaversioner

Nya installationer använder `schema.sql` version 7. Äldre databaser uppgraderas
steg för steg med `migrate-1-to-2.sql` … `migrate-6-to-7.sql`:

1. Stoppa applikationer och underhåll.
2. Ta och verifiera en backup med den gamla kodrevisionen.
3. Kör migreringarna i ordning som databasens ägare. De nekar fel startversion.
4. Kontrollera readiness och roller innan trafik öppnas.

| Version | Tillför |
|---|---|
| 2 | SignMessage, säkerhetskod, registreringsspärr efter återställning |
| 3 | Registreringsinformation och återkallelse ([protokoll](../../docs/drift/registreringsinformation.md)) |
| 4 | Gallringsjournal för kvitton ([gallring](../../docs/drift/gallring-samtycken.md)) |
| 5 | Underskriftstext undantas från generell gallring |
| 6 | Personlänkar som finns kvar efter profilgallring |
| 7 | Raderingsjournal ([radering](../../docs/drift/radering-rattighetsarende.md)) |

Äldre backuper återställs med sin egen kodrevision i en stängd miljö och
migreras innan ny kod ansluter.

## Tester

`cluster.yml` startar PostgreSQL 18.6 och OpenBao 2.7.1 och kör `test_cluster.py`
och `test_key_recovery.py`: roller, engångskonsumtion, parallella beslut,
nyckelbyte, bortfall av instans eller nyckeltjänst, rotation, gallring,
återställning och ledarbyte i Raft. Kapacitetsprovet gäller autentisering, inte
registrering, och är inget mått på maxkapacitet.
