# Tjipp

Mobil e-legitimation som utfärdas med passets chip. Under utveckling.
Tjipp är inte granskad av Digg och har ingen godkänd tillitsnivå.

| Mapp | Innehåll |
|---|---|
| `ios/` | iPhone-appen |
| `android/` | Android-demo och testlabb |
| `verification/` | Pass- och bildkontroll, register, spärr |
| `prototype/` | IdP och testtjänst för SAML och OIDC, underskrift |
| `deployment/` | Containrar, drift, backup och spärrtjänst |
| `integrations/` | Underlag för tjänster som vill ansluta (MIT) |
| `docs/` | Arkitektur och teknisk dokumentation |

Börja med [arkitekturen](docs/arkitektur.md). Testinstruktioner finns i
[docs/testning.md](docs/testning.md), säkerhetsfrågor i [SECURITY.md](SECURITY.md).

Tjipp använder egna identifierare under `https://idp.folkidentitet.se/ns/`
för autentiseringskontext och attribut tills en tillitsnivå är beviljad.

## Licens

[EUPL-1.2](LICENSE). Undantag: `integrations/` har [MIT](integrations/LICENSE).
Tredjepartskomponenter behåller sina licenser, se [THIRD_PARTY.md](THIRD_PARTY.md).
Användning av den driftade tjänsten kräver avtal.
