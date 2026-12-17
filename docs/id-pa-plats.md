# ID på plats

Innehavaren vänder kortet under **Mitt ID**. Kontrollanten skannar en ny QR-kod
vid varje möte och jämför ansiktet med bilden på sin egen skärm, aldrig med
innehavarens skärm. Se [kontrollantens läsare](../verification/meeting-reader/README.md).

Avstängt som standard. Ingen verklig källa för styrkt bilddatum och tillitsnivå
är ansluten, och utan den lämnas ingen bild ut.

## Krav

| Krav | Lösning |
| --- | --- |
| K5.3 | Tillägg i utfärdardeklarationen (bolagsunderlaget): elektronisk avläsning och ansiktsjämförelse vid varje möte. |
| K7.1–K7.2 | Innehavaren godkänner mottagare, syfte och jämförelsekod med ny enhetssignatur. Servern kontrollerar giltighet och spärr vid utlämning. |
| K9.1 | Eget val vid registrering. Bilden är originalet ur signerad DG2. En betrodd källa intygar bilddatum och nivå 3 eller 4. |
| K9.2 | Nytt signerat nivåbesked vid varje utlämning. Läsaren verifierar en Ed25519-signatur över bild, möte, mottagare, kod och sitt slumpvärde. |

## Förlopp

| Steg | Vem | Vad |
| --- | --- | --- |
| Registrering | Innehavare | Servern anger `meetingPortraitAvailable`; valet `meetingPortrait: true` ingår i det attesterade chipunderlaget. |
| Öppna | Innehavare | `meeting-open` ger `tjipp:meeting:v1:` + 64 hextecken, giltig i 90 s. |
| Skanna | Läsare | `POST /meeting/claim` binder mötet till läsaren. Första anspråket vinner. Svar: sex siffror. |
| Jämför | Innehavare | `meeting-status` visar mottagare, syfte och siffror. Avbryt med `meeting-cancel`. |
| Godkänn | Innehavare | `meeting-share` efter ny lokal verifiering. Inloggning och underskrift kan inte godkänna delning. |
| Hämta | Samma läsare | `POST /meeting/collect` ger namn, originalbild och bindning. Engångs; visas högst 30 s. |
| Radera | Innehavare | `meeting-delete`, spärr, nyckelbyte eller återkallat kvitto tar bort bilden. |

QR-koden bär ingen identitet, bild eller hemlighet. Läsaren använder HTTPS,
exakt Origin och egen bärartoken.

## Lagring

Originalet (JPEG eller JPEG 2000) lagras utan omkodning i `meeting_portraits`,
krypterat med AES-256-GCM och bundet till identitet, enhetsnyckel och
profilversion. Det gallras med profilen, tas bort vid återställning och ingår
aldrig i backup eller i vanliga inloggnings- och underskriftssvar.

## Konfiguration

Bara SQLite med en worker. Lägg till `meetingConfigFile` (absolut sökväg,
läge 0600, utanför Git) först när en verifierad beviskälla finns:

| Fält | Innehåll |
| --- | --- |
| `signer` | Utfärdarens Ed25519-nyckel, PKCS#8 DER base64 |
| `anchor` | Beviskällans publika Ed25519-nyckel, SPKI DER base64; inte samma som `signer` |
| `evidenceSocket` | Beviskällans Unix-socket |
| `readers` | `audience`, `name` och `secret` (minst 32 slumpbyte, base64url) per läsare |

### Beviskällan

Tjipp skickar en JSON-rad via `ipc_support.request` med `type`, `origin`,
`credentialId` och `nonce`. Svaret är `{"ok": true, "result": {"payload", "signature"}}`
där payload upprepar frågan och lägger till `level` (3 eller 4) och `validUntil`.

- `tjipp-photo-proof-v1` (registrering) skickar även `readAt`, `identityDigest`
  och `portraitDigest`, och kräver `identifiedAt`, `reference` och `photoDate`.
  Bilden får vara högst fem år.
- `tjipp-credential-proof-v1` (utlämning) skickar även `profileVersion`.

## Prov

```sh
cd verification
python3 -m unittest -v test_meeting test_meeting_store
node --test meeting-reader/test.mjs
REQUIRE_JP2_WORKER=1 python3 -m unittest discover -s meeting-reader -p 'test_render.py' -v
```

Det sista kräver Linux med Landlock ABI 3. Kvar före drift: verklig beviskälla,
prov på fysisk telefon och läsare, och beslut om personuppgiftsbehandlingen.
