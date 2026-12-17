# Ombud och kommunprov

Det publika kontraktet och klienten för e-tjänster finns i
[integrations/docs/kommunintegration.md](../integrations/docs/kommunintegration.md).

## HTTPS-prov

```sh
(cd verification/age_wallet && npm ci --ignore-scripts --omit=optional)
cd verification && python3 -m unittest -v test_delegation test_municipal_https
```

Den publika klienten körs mot en lokal TLS-server med den riktiga
mdoc/HPKE-verifieraren. Provet går igenom alla fem API-operationerna och nekar
fel sajt, fel origin, återspelning, utgång, falskt åldersbesked och okänt
certifikat. Utfärdare och plånbok är syntetiska.

## Ombudskontroll

`verification/delegation.py` har ingen HTTP-rutt och ingen standardkälla.

- Servern skapar `AuthenticatedPerson` först efter verifierad inloggning.
  Subjekt från webbläsaren eller anonyma åldersbevis duger inte.
- `DelegationPolicy.decide(person, principal=..., permission=...)` frågar källan
  på nytt för varje åtgärd. Resultatet är ingen återanvändbar token.
- Källadaptern returnerar `Evidence` först när den har verifierat källans svar.
  `checked_at` är tiden för just den kontrollen.

## Mina ombud (nästa adapter)

Kräver avtalad API-klient hos kommunen. Underlag: API 2.1.2, dokumentation 2.4.

- Token via `client_credentials`; interaktivt `user:self`/`user:other` med signerad `X-Id-Token`.
- Fast `X-Service-Name`; avgränsa till rätt parter och behörighet.
- Verifiera svaren mot tredje mans betrodda JWKS, aldrig en nyckel-URL ur svaret.
- Kontrollera behörigheten igen vid själva åtgärden.

Källor: [API](https://admin.minaombud.se/info/api),
[dokumentation](https://static.minaombud.se/dokument/Mina-ombud-API-dokumentation.pdf),
[exempel](https://github.com/bolagsverket/mina-ombud-samples).
