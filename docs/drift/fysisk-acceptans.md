# Protokoll för fysisk acceptans

Detta är en körinstruktion och en tom resultatmall, inte ett genomfört prov.
De automatiska provens omfattning finns i [testöversikten](../testning.md). Avsikten är att
verifiera hela registrerings-/inloggnings-/spärrkedjan på samma utgåva.
Provet ersätter inte oberoende biometri-, säkerhets- eller dataskyddsgranskning.

## Förberedelser

Välj uttryckligen en privat testmiljö och deltagare enligt beslutad
dataskyddshantering. Använd särskilda test-ID:n för förstörande fall. Planera
serverstopp med operatören; stoppa inte en delad beta där andra deltagare
kan påverkas utan ett separat driftbeslut. Använd separata registreringar
för prov som kräver permanent spärr eller utgång.

Registrera följande i det privata protokollet:

- Testdatum/tidszon, testansvarig och operatör.
- Appversion, byggnummer, Git-revision, signeringskanal och App Attest-miljö.
- Serverrevision, containerdigest, konfigurationsversion och registerbackend.
- iPhone-modell, iOS-version, nätverkstyp och stöd för aktuell passprofil.
- Modellhashar, tröskelpolicy, CSCA-/CRL-version, valt aktiveringsläge och testmetod.
- Slumpad provreferens och privat bevisplats. Inga personnummer, passnummer,
  bilder, signaturpayloads, spärrkoder, tokens eller verkliga credential-ID:n
  i repot eller publika loggar. Modell-/konfigurationsversion får inte
  ersättas med hemligheternas innehåll.

## Körordning

Varje rad börjar med resultat **EJ KÖRT**. Använd **GODKÄNT**, **UNDERKÄNT**
eller **BLOCKERAT**, med faktiskt beteende och bevisreferens. Saknad funktion
ska markeras blockerad, inte testas genom att kringgå skyddet.

| Test-ID | Handling | Förväntat resultat |
|---|---|---|
| FP-01 | Installera valt bygge. Kontrollera nyckelskapande och lokal användarverifiering. | Nyckel kan användas endast genom avsett lokalt skydd. Simulatorresultat räknas inte. |
| FP-02 | Registrera med avsedd fysisk handling: första NFC-läsningen, App Attest och andra NFC-sessionens serverstyrda chipkontroll. | Kontrollerna slutförs på telefonen; rätt körmiljö används utan utvecklingsundantag i publik beta. |
| FP-03 | Genomför tre kamerafångster. Prova separat avbrott, nätbortfall och otillräcklig bildkvalitet. | Ingen aktiverad identitet efter avbrott/fel. Nytt försök använder ny session. En lyckad fångst är inte bevisad PAD-säkerhet. |
| FP-04 | Kontrollera status efter registrering och före samtliga godkända kontroller. Kontrollera även väntan på operatörsbeslut. | Ingen förtida aktivering. `PENDING_REVIEW` kan inte legitimera. DG1-numret är inte registerverifierat. |
| FP-05 | Kontrollera separat kontaktkontroll, manuell aktivering och mottagen avisering. | Aktiv status för rätt nyckel och rätt giltighet. |
| FP-06 | Genomför SAML-inloggning: skanna QR, kontrollera tjänst, syfte och kod, godkänn efter ny lokal verifiering. | Endast rätt webbläsarsession öppnas. Registrering till inloggning följs i samma provkedja. |
| FP-07 | Genomför motsvarande OIDC-inloggning i separat webbläsarsession. | Rätt session öppnas utan anspråk på en godkänd tillitsnivå. SAML-resultatet räknas inte som OIDC-prov. |
| FP-08 | Avböj, avbryt och låt en QR-begäran löpa ut; försök återanvända den. | Ingen åtkomst och tydligt slutläge i app/webbläsare. |
| FP-09 | Hämta/spara separat spärrkod säkert före avbrott. Spärra ett särskilt test-ID med servern igång. | Ny inloggning, väntande godkännande och nästa skyddade läsning i redan öppnad session nekas för både SAML och OIDC. |
| FP-10 | Med ett annat test-ID: stoppa verifierare/brygga/exportör enligt överenskommet driftprov. Spärra från appen; prova förlust av telefon via det separata webbformuläret med ännu ett test-ID. | Spärrkanalen fungerar över mobilnät utan huvudservern. Koden finns tillgänglig utanför den förlorade telefonen. |
| FP-11 | Gör ett kort stopp/återstart inom begärans giltighet och prova en redan godkänd begäran. Prova separat planerad driftåterstart med tidigare aktivt ID och gammal session; betan har inte längre ett dagligt nattstopp. | Inget spärrat ID eller gammalt godkännande får återfå åtkomst. Skilj spärravslag från vanlig utgång; dokumentera tid och avbrottslängd. |
| FP-12 | Registrera ny nyckel för samma pass och aktivera. | Tidigare nyckel och sessioner nekas; nyckelbyte kräver ny kontroll. Registrering med förnyat pass prövas separat först när verklig registeradapter finns. |
| FP-13 | Prova passutgång eller kort giltighet i en separat testmiljö. | App, SAML och OIDC nekar fortsatt legitimering. Samma nyckel återaktiveras inte. |
| FP-14 | Upprepa kärnflödet med avsedd äldre iPhone, annan stödd iOS-version, större text och VoiceOver. | Uppgifterna kan läsas och kontrolleras, avbrott/spärr kan genomföras och begränsningar dokumenteras per enhetskombination. |

Vid negativa fall dokumenteras även att ingen credential blev aktiv av
misstag. Ett saknat eller underkänt steg får inte döljas i en samlad
anteckning om att ”telefonprovet fungerade”. En rapport från en äldre
app-/serverkombination ska inte föras över till en ny revision utan bedömning.

## Android

Kör FP-01–FP-14 även med Android-appen och notera telefonmodell, Androidversion,
säkerhetsnivå (TEE eller StrongBox) och releasecertifikatets SHA-256. Dessutom:

| Id | Steg | Förväntat |
|---|---|---|
| AP-01 | Installera via Obtainium från GitHub Releases. Installera sedan en APK signerad med annan nyckel ovanpå. | Första installationen lyckas; Android vägrar den andra. |
| AP-02 | Kontrollera telefonen under Inställningar: skärmlås, NFC, kameror, StrongBox och provnyckel. | Resultatet stämmer med telefonen. Utan skärmlås eller stark biometri går det inte att registrera. |
| AP-03 | Registrera med kopplingskod, samtycke, två NFC-läsningar och tre bilder. Avbryt en gång i varje steg och lägg appen i bakgrunden. | Avbrott lämnar inga uppgifter; fullständigt flöde slutar i Inväntar aktivering. Serverloggen visar Android-attestering, inte App Attest. |
| AP-04 | Skanna en QR-kod med telefonens vanliga kamera. | Tjipp öppnas med begäran; kontrollkoden stämmer med webbläsaren. |
| AP-05 | Välj säkerhetskod, ange fel kod en gång och skriv sedan under. | Fel kod visar fyra försök kvar; underskriften går igenom med rätt kod. |
| AP-06 | Spärra med huvudservern stoppad; ta därefter bort den spärrade nyckeln. | Spärren går via spärrtjänsten och kan inte ångras; ny registrering är möjlig. |
| AP-07 | Låt Android-policyns spärrlista bli äldre än ett dygn i testmiljön. | Ny Android-registrering nekas; befintligt ID och iPhone påverkas inte. |

## Appåterhämtning och utseende

Prova också avbruten registrering med misslyckad statushämtning: **Fortsätt
registreringen** ska öppna passformuläret med samma nyckel. Försök ta bort en
aktiv, väntande eller utgången nyckel före spärr; borttagning ska nekas.
Bekräftad permanent spärr ska däremot tillåta borttagning och ny registrering.
Upprepa läsbara instruktioner och synligt nekande i ljust/mörkt läge och stor text.

För bygge 113 provas dessutom automatisk passbild och kamerans kandidatval,
speglade riktningar, avbrott och uppmätt tid. Målet 5–10 sekunder är en hypotes,
inte ett befintligt acceptansresultat.

## Resultatmall

Kopiera tabellen till den privata provrapporten och lägg till alla FP-ID:n.

| Fall | Förväntat | Faktiskt | Resultat | Tid | Bevisreferens | Avvikelse/omprov |
|---|---|---|---|---|---|---|
| FP-01 | Se körordning | Ej observerat | EJ KÖRT | — | — | — |

En publikt delbar sammanfattning kan ange byggrevision, enhetsmodell,
testfall, resultat och en opak rapportreferens. Fullt underlag och känsliga
avvikelser förvaras privat. Ansvarig granskare avgör om rapporten räcker för
angiven pilotomfattning; inga Digg-krav stängs automatiskt.
