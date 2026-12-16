# Utveckling

App, server och integrationsmaterial ligger i samma repo. Licens: [LICENSE](../LICENSE).

## Bygg och ändra

| Del | Miljö och instruktion |
|---|---|
| Verifierare och SAML | Linux x86_64, [installation](../verification/README.md) och [serverworkflow](../.github/workflows/prototype.yml) |
| iPhone | macOS, Xcode och [appens bygginstruktion](../ios/README.md) |
| WebAuthn och underskrift | JDK, Node och Chromium enligt [protokollabbet](../prototype/README.md) |
| Containers | Docker och [bygginstruktion](../deployment/build/README.md) |

1. Utgå från `main` och samla ändringen i en pull request.
2. Uppdatera kod, relevanta tester och körinstruktion tillsammans.
3. Kör [berörda kontroller](testning.md). Ange revision, resultat och ej körda delar.
4. Vid beroendeändringar: kontrollera källa och säkerhetsmeddelanden; uppdatera
   lås, SBOM och attribution tillsammans.

Låsfiler, projektgenerator och workflows anger byggversionerna. Pythonlåsen
avser Linux x86_64; hashkraven får inte tas bort för en annan plattform.

## Kontroller och leverans

[Assurance checks](../.github/workflows/assurance.yml) startas manuellt för vald
revision. `assurance-gate` kräver godkända resultat för server, register,
pilotcontainer, iPhone, infrastruktur och beroenden. Fel, avbrott och överhoppade
jobb innebär att kandidaten inte är verifierad. CI använder syntetiska data.

[Skyddsförslaget](../.github/branch-protection.json) anger önskade regler;
[GitHubs inställningar](https://github.com/Jtensetti/tjipp/settings/rules)
visar de verkställda. Ett manuellt workflow körs inte automatiskt för en PR;
full verifiering måste startas på PR-grenens aktuella revision före merge.

Följ [kandidat och återgång](releasekandidat.md) före installation.
Produktionsutgivning kräver oberoende säkerhetsgranskning och ett behörigt
releasebeslut. Merge, byggning och driftsättning är separata steg.

## Beroenden och bevis

[Den dagliga beroendekontrollen](../.github/workflows/dependencies.yml) granskar
låsta Maven-, Python-, npm-, Swift- och actionversioner mot OSV. Fel och
ofullständiga svar ger felstatus. [Dependabot](../.github/dependabot.yml)
föreslår uppdateringar; varje förslag ska granskas och provas.

OSV täcker inte alla OS-lager, modeller och byggverktyg. Se
[säkerhetsinformationen](../SECURITY.md#kända-begränsningar).
CI-artefakter gallras. Exportera nödvändiga releasebevis till avsett arkiv före
utgång.
