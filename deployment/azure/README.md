# Svensk drift för Tjipp

`sweden.bicep` förbereder en separat resursgrupp i **Sweden Central** och
två Azure Policy-definitioner i prenumerationen. `restrict.bicep` tilldelar
reglerna endast på den valda gruppen. Inga servrar, DNS-poster, nycklar eller
data skapas av mallen. Ingen automatisk driftsättning är kopplad till GitHub.

- `validation` och `production` har egna grupper. Använd syntetiska handlingar
  i validering. Kontrollera att namnen inte används av annan verksamhet.
- Alla resurser som bedöms i [läget Indexed](https://learn.microsoft.com/azure/governance/policy/concepts/definition-structure-basics#mode)
  måste använda `swedencentral`. Varken `northeurope` eller `global` får undantag.
- Lagringskonton får endast ha lokal redundans eller zonredundans.
  Ingen automatisk kopiering till andra regioner ska aktiveras för databas,
  disk, logg, arkiv eller register.

## Kontrollera planen

Kompilera lokalt och kontrollera den genererade ARM-mallen utan Azure-konto.

```sh
bicep build deployment/azure/sweden.bicep --outfile /tmp/tjipp-arm.json
python3 deployment/azure/check.py /tmp/tjipp-arm.json
```

Vid åtkomst till rätt prenumeration kan [what-if](https://learn.microsoft.com/sv-se/cli/azure/deployment/sub#az-deployment-sub-what-if)
förhandsgranska ändringarna. Bekräfta först prenumeration och kostnadsram.
Avbryt om befintliga definitioner eller resurser skulle ändras oavsiktligt.

```sh
az deployment sub what-if --subscription "$SUBSCRIPTION_ID" \
  --location swedencentral --template-file deployment/azure/sweden.bicep \
  --parameters environment=validation
```

Verifiera efter tilldelning att båda reglerna tillämpas och att fel region och
georeplikering verkligen nekas innan någon tjänst flyttas. Reglerna täcker
inte alla underresurser, repliker, nätverksvägar eller externa tjänster.
Kontrollera hanterade säkerhetskopior, OpenBao, loggar, fysisk hantering av
granskningsbilder, aviseringar, DNS, enhetsattestering och databehandlingsavtal
separat. Regionval för applikationsdata ger ingen garanti för appbutikernas
eller det globala kontrollplanets geografiska hantering.

Före trafikbyte behövs en ersättare för extern spärr och avisering, svenskt
arkiv, verifierade [certifikat och mobilbyggen](../mobile/README.md),
[registrering och gallring](../../docs/drift/utfardande.md), belastningsprov och
en migreringsövning med återgång. Använd aldrig vanlig katastrofåterställning
som migreringsmetod. Den spärrar återlästa nycklar. Jämför giltighet, spärrar,
öppna ärenden och samtyckeskvitton före och efter övningen. Behåll spärrar som
inkommer under överlappningen även vid återgång till den äldre tjänsten.
