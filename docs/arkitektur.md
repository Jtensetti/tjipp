# Arkitektur

Tjipp består av appar för iOS och Android, en verifieringsserver med register och en
Java-process för SAML och OIDC. En separat spärrtjänst fungerar även när
servern är nere.

## Komponenter

| Del | Kod | Uppgift |
|---|---|---|
| Appar | `ios/PassportCapture/`, `android/` | Läser chipet i pass eller nationellt id-kort, tar bilder, håller enhetsnyckeln och godkänner inloggningar. |
| Verifierare | `verification/server.py`, `native.py`, `face.py`, `pad.py` | Kontrollerar enhetsattestering, dokumentunderlag och bilder. |
| Dokumentkontroll | `prototype/…/lab/proofing/` | Kontrollerar SOD-signatur, kedja till CSCA, datagruppshashar och MRZ (Bouncy Castle, JMRTD). |
| Register | `verification/wallet.py`, `identity.py` | Binder profilen till enhetsnyckeln. Aktivering, utgång och spärr. |
| IdP | `prototype/…/lab/idp/` | Sweden Connect-IdP som väntar på appens godkännande. |
| Testtjänst | `prototype/…/lab/RelyingParty.java` | Tar emot SAML-svar och kontrollerar spärrstatus vid varje läsning. |
| Spärrtjänst | `deployment/continuity/` | Spärr och avisering, oberoende av verifieraren. |
| Åldersintyg | `verification/age_*.py` | Separat labb utan åtkomst till identitetsregistret. Se [åldersverifiering](aldersverifiering.md). |

Registret och IdP:n pratar via en Unix-socket med ett fåtal tillåtna
operationer. IdP:n kan inte aktivera ID:n.

## Registrering

1. Appen skapar en hårdvaruskyddad P-256-nyckel.
2. Användaren läser informationen och gör två val. Appen binder valen till den attesterade
   enheten innan den läser id-handlingen. Se [registreringsinformation](drift/registreringsinformation.md).
3. Appen läser DG1, DG2, DG14 och SOD. Servern kontrollerar signaturkedjan
   till CSCA och hasharna. Signerat DG1 avgör om handlingen är ett pass (TD3)
   eller ett [svenskt nationellt id-kort](nationellt-id-kort.md) (TD1).
4. Servern kör PACE och Chip Authentication mot chipet genom telefonen.
   Sessionsnycklarna lämnar aldrig servern. Det visar att chipet är äkta,
   men inte att handlingen ligger vid telefonen. Relä är inte provat.
5. Appen tar tre bilder: rakt fram, vänster och höger. Servern bestämmer
   ordningen och kontrollerar vridningen själv.
6. YuNet och SFace jämför bilderna med fotot från chipet. MiniFASNet bedömer liveness.
   Trösklarna är inte kalibrerade.
7. Godkänd kontroll ger ett ID i läget `PENDING_REVIEW`. En operatör aktiverar det.

Servern tillåter högst fem analyser per handling under ett rullande dygn.
Nyregistrering är stängd som standard ([registreringspaus](drift/registreringspaus.md)).

App Attest visar att anropen kommer från appen, inte att bilderna kommer från
kameran.

TestFlight-piloten med automatisk aktivering avslutades 1 december 2026. Den koden är borttagen.

## Inloggning med SAML

1. Tjänsten skickar en signerad AuthnRequest till IdP:n.
2. IdP:n visar en QR-kod med begärans ID.
3. Appen visar tjänst, syfte och kontrollkod. Användaren godkänner med
   Face ID eller Touch ID, och appen signerar.
4. IdP:n svarar med ett signerat och krypterat SAML-svar med kontexten
   `https://idp.folkidentitet.se/ns/loa/passport-native/v1`.

En begäran gäller 120 sekunder och kan bara användas en gång.

Testtjänsten får namn, födelsedatum från MRZ, tjänstespecifikt subjekt,
nyckelreferens och profilversion. Bara passprofiler har ett förminskat foto.
Dokumenttypen förmedlas inte till tjänsten.

SignMessage och SAD (Sweden Connect DP 1.9 §7) stöds. Testtjänsten skapar en
PAdES-signatur med en test-CA som ingen litar på. Se [prövningsunderlag](provningsunderlag.md).
OIDC använder samma godkännandeflöde, se [OIDC](oidc-pilot.md).

## Livscykel

| Tillstånd | Nästa steg |
|---|---|
| `PENDING_REVIEW` | Aktivering inom 24 timmar, annars spärr. |
| `ACTIVE` | Utgång, spärr eller ersättning med ny nyckel för samma handling. |
| `EXPIRED`, `REVOKED` | Ny registrering krävs. |

En annan handling med samma namn och födelsedatum slås inte ihop med ett
befintligt ID. Byte av handling kräver [registerbindning](drift/registerbindning.md),
som ännu saknar registeranslutning.

[ID på plats](id-pa-plats.md) är ett frivilligt tillägg för pass. Originalbilden lagras krypterad separat och lämnas bara ut till en behörig kontrollant, aldrig i inloggnings- eller underskriftssvar.

## Lagring

- Profil och passfoto krypteras med AES-256-GCM.
- Dokumentnummer, rå chipdata, kamerabilder och ansiktsmallar sparas inte.
- Publika nycklar, status och händelser sparas okrypterade.

Det finns två driftlägen:

- **SQLite** (`serve.py`) körs på en nod. Den som administrerar servern når
  både profilnyckeln och aktiveringen.
- **PostgreSQL och OpenBao** (`cluster_serve.py`) krypterar profiler i
  OpenBao Transit. Registrering, inloggning och underhåll har olika
  databaskonton, och aktivering kräver två olika konton. Underskrift stöds
  inte ännu i detta läge. Se [klusterdrift](../deployment/cluster/README.md).

Återställning från backup spärrar alla återställda nycklar och stänger
registreringen i 24 timmar. Se [återställningsbindning](drift/aterstallningsbindning.md).

## Förtroendegränser

| Gräns | Skydd |
|---|---|
| Telefon → verifierare | HTTPS, App Attest och signerade anrop. Identitetsuppgifter från klienten används aldrig som verifierade. |
| Verifierare → passkontroll | Fast binär och CSCA som operatören väljer. Inga tillitsankare hämtas över nätet. |
| Register → IdP | Unix-socket med begränsade rättigheter. Ingen aktivering. |
| Register → profilnyckel | Nyckeltjänsten lämnar aldrig ut nyckeln. |
| Webbläsare → IdP och testtjänst | TLS, CSP, CSRF-skydd och sessionsbindning. |
| Operatör → register | Lokal CLI. Ingen rollseparation. |

## Kvar att göra

Kalibrerad biometri och liveness, skydd mot bildinjektion och NFC-relä,
registerkontroll, HSM, rollseparation och fler fysiska enhetsprov.
Se [testning](testning.md) och [säkerhet](../SECURITY.md).
