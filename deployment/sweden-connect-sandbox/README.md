# Sweden Connect Sandbox

En syntetisk IdP för Sweden Connects sandbox. Den är helt skild från
telefonpiloten och får aldrig använda det riktiga registret eller riktiga pass.
Den intygar bara `https://idp.folkidentitet.se/ns/loa/lab-simulated` och nekar
LoA3. Testidentiteterna nollställs vid varje start och gäller en timme.

Koden innehåller:

- `sandbox-init`: engångsnycklar för TLS och SAML, en separat
  federationsnyckel (RSA-3072) och sandboxens publika tillitsankare.
- `sandbox-idp`: den syntetiska IdP:n på `127.0.0.1:9443`.
- SP-metadata hämtas signerad från sandboxen och kontrolleras mot Diggs
  certifikat.
- OpenID Federation Entity Configuration via Sweden Connect Spring
  Authentication Server 1.0.3.

## Bygg och kör (JDK 21, Linux)

```sh
cd prototype && ./mvnw -B -ntp clean verify
mkdir -p /srv/tjipp-sandbox
cp ../deployment/sweden-connect-sandbox/settings.example.json /srv/tjipp-sandbox/settings.json
java -jar target/isolated-eid-lab.jar sandbox-init /srv/tjipp-sandbox/keys
java -jar target/isolated-eid-lab.jar sandbox-idp /srv/tjipp-sandbox/keys /srv/tjipp-sandbox/settings.json
```

Nycklarna gäller 30 dagar och använder labblösenordet. Kör som en egen
oprivilegierad användare. `nginx.example.conf` är en mall för ingressen. Lägg
aldrig HTTP Basic på SSO-, metadata- eller OIDC-adresser.

Adresser: SAML entityID `https://idp-sandbox.tensetti.io/idp`, OIDC issuer
`https://idp-sandbox.tensetti.io`.

### Render

`Dockerfile.render` och `settings.render.json` gäller
`https://tjipp-sweden-connect-sandbox.onrender.com`. Ersätt adressen ovan med
den. Containern kör som 10001 och kontrollerar `nginx -t` vid bygget.

Nginx sätter `SameSite=Lax` på `__Host-lab-idp` så att Safari behåller sessionen
vid omdirigering från den externa testtjänsten. Godkännanden kräver fortfarande
exakt Origin, CSRF-token och flödestoken. Vidga inte regeln.

```sh
python3 deployment/sweden-connect-sandbox/test_render_nginx.py
```

TLS-, SAML- och federationscertifikaten skapas tillsammans när avbilden byggs.
En omstart återanvänder samma certifikat. GitHub-jobbet *Render sandbox certificates*
läser publicerad SAML-metadata dagligen och larmar en vecka före förfall.

Vid larm eller `CertificateExpiredException` från `SandboxKeys.validate`:

1. Kontrollera tjänstens repo, revision och Dockerfile i Render. Samordna nyckelbytet
   med den som sköter sandboxregistreringen. Den 25 december 2026 körde tjänsten
   revision `54abff4` från det arkiverade repot `Jtensetti/openID`, med manuell
   driftsättning. En push till Tjipp återställer därför inte tjänsten på egen hand.
2. Bygg **exakt den avsedda revisionen med rensad byggcache**. För en historisk
   revision behöver både commit och cacheval anges. Arkivets `main` låg på
   `ab5e513`, en annan revision än den som kördes. Då en ny avbild byggs
   utan cache körs `sandbox-init` och alla lokala testcertifikat förnyas tillsammans.
   En planerad rotation kan också göras genom att höja `SANDBOX_KEY_GENERATION`
   i Dockerfilen och bygga den granskade revisionen.
3. Kontrollera att `/healthz` svarar och att `/saml2/metadata` ger rätt entityID
   och nytt certifikat. Verifiera även OIDC:s signerade Entity Configuration.
4. Uppdatera registreringen för berörda protokoll och prova inloggningen hos
   sandboxens externa testklient. En frisk container visar bara att IdP:n startat.

## Kontroll före registrering

```sh
curl -fsS https://idp-sandbox.tensetti.io/saml2/metadata -o tjipp-idp.xml
curl -fsS https://idp-sandbox.tensetti.io/.well-known/openid-federation -o tjipp-entity.jwt
curl -fsS https://idp-sandbox.tensetti.io/.well-known/openid-configuration -o tjipp-discovery.json
```

- SAML: en IDPSSODescriptor, rätt entityID och certifikat, ingen LoA som inte
  är beviljad. Validera på https://validator.swedenconnect.se/.
- OIDC: signerad JWT med `typ=entity-statement+jwt`, `iss=sub`, aktiva nycklar
  och `authority_hints` med `https://fed.sandbox.swedenconnect.se/im-reg-sc-op`.
  Verifiera signaturen med ett JOSE-bibliotek.

## Registrering

Kräver administratörsinloggning från Digg (swedenconnect@digg.se).

**SAML** på https://md.sandbox.swedenconnect.se/mdreg/home: validera den
genererade XML:en, lägg till posten `TjippSandboxSynthetic` och kontrollera att
den publiceras i `.../metadata/mdx/role/idp.xml`.

IdP:n tar emot RSA-SHA256 och ECDSA-SHA256 från betrodda metadatanycklar
(Deployment Profile 1.9, avsnitt 8.2). SHA-1 och osignerade begäranden nekas.

**OIDC** på https://portal.sandbox.swedenconnect.se/: registrera en OpenID
Provider med issuer-adressen ovan. Begär inget Trust Mark för LoA.
Profilkontrollen kan underkänna den simulerade kontexten; notera felen, hitta
inte på LoA3.

## Externa prov

På https://testclient.sandbox.swedenconnect.se/:

1. SAML, testklientens signerade SP, Tjipp Sandbox, HTTP-Redirect,
   `ForceAuthn=true`, ingen LoA3.
2. Godkänn med `TEST-CREDENTIAL-alice`.
3. Kontrollera signatur, InResponseTo, audience, recipient, tider och kontext.
4. Negativa fall: osignerad begäran, fel nyckel, fel issuer eller ACS,
   återspelning, utgången begäran, `IsPassive=true` och LoA3 ska nekas.

För OIDC: Authorization Code med PKCE via sandboxens trust anchor. Signature
Extension räknas inte som provad förrän en extern klient har verifierat den.

Spara privat: commit, CI-körning, metadata med SHA-256, verifierad Entity
Configuration, valideringsresultat och externa provresultat. Inga nycklar eller
sessioner i publika issues.

Godkända prov visar teknisk samverkan i sandboxen, inte godkännande från Digg.

## Tillitsankare

Publicerade av Sweden Connect 2026-10-22:

- SAML-signeringscertifikat, SHA-256
  `86b5306355636b184de4b0e29c7c417429ece79164fb4680acf0b5f28b1cc0ea`
- Trust anchor (EC P-521), kid `x8vWKOCUciPdbte5wyXkY4404TSwi8cok3Zrfj-f7PQ`

Byter Digg nycklar: kontrollera den officiella källan innan nya ankare checkas in.

Källor: [registrering](https://sandbox.swedenconnect.se/home/register.html),
[SAML](https://sandbox.swedenconnect.se/home/saml.html),
[federationsstruktur](https://docs.swedenconnect.se/federation/oidf-structure.html),
[OIDC-metadata](https://docs.swedenconnect.se/federation/oidc-metadata-requirements.html).
