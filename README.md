# Tjipp

Tjipp är en mobil e-legitimation för iPhone och Android. Registreringen
använder chipet i ett pass eller ett [svenskt nationellt id-kort](docs/nationellt-id-kort.md)
från Polisen. Den som registrerar sig kan välja automatisk jämförelse
eller mänsklig granskning av tre ansiktsbilder.

| Mapp | Innehåll |
|---|---|
| `ios/` | iPhone-appen |
| `android/` | Android-appen |
| `verification/` | Dokument- och bildkontroll, register, spärr |
| `prototype/` | IdP och testtjänst för SAML och OIDC, underskrift |
| `deployment/` | Containrar, drift, backup och spärrtjänst |
| `integrations/` | Underlag för tjänster som vill ansluta (MIT) |
| `docs/` | Arkitektur och teknisk dokumentation |

Börja med [arkitekturen](docs/arkitektur.md). Se även [utfärdande och bildhantering](docs/drift/utfardande.md)
och [paketering av apparna](deployment/mobile/README.md). Testinstruktioner finns i
[docs/testning.md](docs/testning.md), säkerhetsfrågor i [SECURITY.md](SECURITY.md).

Tjipp använder egna identifierare under `https://idp.folkidentitet.se/ns/`
för autentiseringskontext och attribut tills en tillitsnivå är beviljad.

## Licens

[EUPL-1.2](LICENSE). Undantag: `integrations/` har [MIT](integrations/LICENSE).
Tredjepartskomponenter behåller sina licenser, se [THIRD_PARTY.md](THIRD_PARTY.md).
Användning av den driftade tjänsten kräver avtal.
