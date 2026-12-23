# Registrering med svenskt nationellt id-kort

Tjipp stöder Polisens nationella id-kort med resehandlingschip i testflödet.
Skatteverkets id-kort, körkort, uppehållskort och utländska id-kort ingår inte.
Fysiska prov med giltiga kort på båda plattformarna återstår.

## Så går registreringen till

1. Läs registreringsinformationen och välj nationellt id-kort.
2. På iPhone kan du skanna kodraderna på baksidan. På både iPhone och Android
   kan du ange kortnummer, födelsedatum och sista giltighetsdag. Kortnumret
   har åtta eller nio tecken. Den sexsiffriga CAN-koden används inte.
3. Läs chipet med NFC. Lyft telefonen när appen säger till och läs samma
   kort igen för serverns kontroll. Båda läsningarna krävs.
4. Följ anvisningarna för ansiktskontrollen. En godkänd kontroll ger
   `PENDING_REVIEW`. Operatören tar ställning till aktivering.

## Vad servern kontrollerar

Servern bestämmer handlingstyp efter kontroll av signaturen och hasharna.
För nationellt id-kort krävs TD1, dokumentkod `I<`, utfärdarland och
nationalitet `SWE` samt en betrodd svensk CSCA med landskod `SE`.
Båda provkorten i [PRADO 03002](https://www.consilium.europa.eu/prado/sv/SWE-BO-03002/index.html)
och [PRADO 04001](https://www.consilium.europa.eu/prado/sv/SWE-BO-04001/index.html)
har tre rader med 30 tecken. Servern kontrollerar kortnumrets, födelsedatumets
och giltighetsdagens kontrollsiffror samt den sammansatta kontrollsiffran.
Det första frivilliga fältet kan innehålla tolv siffror eller vara tomt.
Århundrade och personnummer härleds aldrig från bilden eller appens inmatning.

Samma [chipkontroll](../verification/README.md#chipkontroll) gäller för
båda handlingarna. En okänd chipprofil eller utebliven kontroll av DG14
avbryter registreringen. En aktuell spärrlista för dokumentsigneraren
visar inte om ett enskilt kort har spärrats. Kontroll av just handlingen
hos [Polisen](https://polisen.se/tjanster-tillstand/pass-och-nationellt-id-kort/giltiga-svenska-resehandlingar/kontroll-av-passnationellt-id-kort/)
återstår som separat kontroll. Automatisk uppslagning ingår inte.

## Bildhantering och kompatibilitet

Kortets chipbild används i minnet för jämförelsen. Ingen miniatyr eller
originalbild sparas i profilen, lämnas ut vid inloggning eller kan väljas
för ID på plats. Passflödet behåller sina bildval. Den interna profilen
för kort har `documentType=SWEDISH_NATIONAL_ID` och saknar `portraitJpeg`.
Befintliga passprofiler behåller sin struktur och sitt sökindex.
Kort och pass med samma nummer får olika index även i OpenBao.
Det befintliga fältnamnet `passportPersonalNumber` används för båda.
SAML- och OIDC-testtjänsterna accepterar att foto saknas.

Uppdatera verifierare, register, IdP och testtjänst tillsammans. De matchar
bland annat den exakta text som visas vid godkännande. Använd uppdaterade
appar för kortprofiler. Inställningen för nyregistrering är oförändrad.
Inför skarp användning behöver ansvarig bedöma rättsligt stöd för åtkomst
och ansiktsjämförelse enligt [artikel 11.6 i EU 2025/1208](https://eur-lex.europa.eu/legal-content/SV/TXT/?uri=CELEX%3A32025R1208)
och uppdatera [registreringsinformationen](drift/registreringsinformation.md).

## Prov på fysisk telefon

Kör samma prov på iPhone och Android med ett giltigt kort och därefter ett
pass. Anteckna appversion, serverrevision, telefonmodell och utfall per steg.
Spara inga nummer, kodrader, bilder eller råa chipsvar i provrapporten.

- Prova båda läsningarna, avbrott, fel kortnummer och byte av handling mellan läsningarna.
- Kontrollera att ansiktskontrollen startar först efter godkänd chipkontroll.
- Kontrollera att kortprofilen saknar porträtt och att ID på plats är avstängt.
- Prova manuell aktivering, inloggning, underskrift och spärr i testmiljön.
- Kontrollera att befintliga passprofiler fortfarande fungerar med foto.
