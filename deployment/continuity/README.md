# Spärrtjänst

En oberoende spärrtjänst i AWS för den publika SQLite-betan. `template.py`
genererar CloudFormation: tre Lambda-funktioner, två DynamoDB-tabeller, en
aviseringskö med felkö och ett HTTP-API.

- Den publika funktionen får bara spärra; den privata får läsa status och spärra.
  Ingen funktion får radera poster eller ändra IAM.
- Registrering sker med villkorad `PutItem`; ett spärrbeslut skrivs aldrig över.
- Tabellerna har kryptering i vila, raderingsskydd och punktåterställning, ingen TTL.
  Återställ aldrig en äldre tabell som auktoritet.

```sh
python3 -m unittest discover -s deployment/continuity -p 'test_*.py' -v
python3 deployment/continuity/template.py > /tmp/openid-continuity.json
```

## Gränssnitt

Privat Lambda-anrop (IAM): `{"operation": "status" | "revoke", "credential": "<64 hex>"}`.
Svaret är `ENABLED`, `REVOKED` eller `UNKNOWN`; `UNKNOWN` ger aldrig åtkomst.
Läsningar är starkt konsistenta. Slutlig konsumtion av en begäran kontrollerar
status på nytt.

Publik `POST /revoke` tar `credential`, `token` och `confirm: true`. Bara
SHA-256 av spärrkoden lagras. Fel kod och okänt ID ger samma svar. `GET /revoke`
visar ett formulär utan skript. Spärrkoden får aldrig ligga i URL eller logg.

Gränser: 0,1 anrop/s (burst 5), två samtidiga Lambda-körningar, 512 MB.

## Koppla verifierare och brygga

Sätt `OPENID_CONTINUITY_CONFIG` till en fil (0600):

```json
{"version":1,"region":"eu-north-1","backendFunction":"arn:aws:lambda:eu-north-1:123456789012:function:your-backend"}
```

och `OPENID_NOTICE_QUEUE_URL` till stackens `NoticeQueueUrl`. Använd
`continuity-compose.yaml` tillsammans med `beta-compose.yaml`. Serverrollen
behöver bara `lambda:InvokeFunction` och `sqs:SendMessage`.

En migrerad wallet får markören `wallet.continuity-required` och vägrar starta
utan konfiguration. Återställ med `recovery.py restore --require-continuity` och
[återställningsbindning](../../docs/drift/aterstallningsbindning.md), och anslut
alltid till den aktuella spärrtabellen.

## Aviseringar

`verification/notices.py` lägger avisering och aktivering i samma transaktion.
Kön innehåller inga adresser eller koder, bara stabila händelse-ID som
konsumenten avduplicerar. `QUEUED` betyder inte levererat. Efter fem misslyckade
försök krävs åtgärd av operatören. Töm utkorgen före planerat stopp.

Kontakt binds med `continuity_operator.py --independently-verified-contact`
(e-post via stdin). Verktyget aktiverar aldrig ett ID; det görs sedan med
`wallet_cli.py`. SES är i testläge: mottagare måste vara verifierade hos SES.

Operatören bevakar utkorg, köns ålder, felkön och SES-studsar. Skicka om från
felkön med samma händelse-ID och kontaktversion.

## Spärrkod i appen

Spärrkoden lagras AES-GCM-krypterad i wallet och lämnas ut i en enhetssignerad
snapshot efter kontaktbindning. Appen sparar den i icke-synkroniserad Keychain
och kan spärra direkt över HTTPS. Innehavaren kan spara koden utanför telefonen.

## Egen spärrdomän

[revocation-domain.json](revocation-domain.json) kopplar en regional HTTPS-domän
till det befintliga API:t. Kontrollera först att den pekar på samma spärrtabell.
Förbered en P-256-nyckel och en reserv, publicera båda SPKI-pinnarna i appen
innan DNS byts, och prova spärr från telefon med plånboksservern avstängd.

## Kvar före skarp användning

- Spärr i en fysisk kedja med stoppad verifierare.
- SQS/SES med verklig kontaktbindning och studshantering.
- Kontaktkontroll som visar att adressen tillhör den passkontrollerade personen.
- Larm och bemanning.
- `SdkLayerArn` till en versionslåst layer från `deployment/aws/requirements.lock`.
