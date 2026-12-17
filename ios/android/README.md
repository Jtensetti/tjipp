# Tjipp för Android

För registrering med privat testserver finns ett separat [Androidlabb](lab/README.md).

Lokal demonstration med påhittade uppgifter. Bygg med Java 17 (Java 21 för Robolectric), Android SDK 35 och Gradle 8.11.1 i denna katalog.

    bash test.sh
    gradle assembleDebug
    adb install -r build/outputs/apk/debug/*-debug.apk

Kontrollera ett osignerat releasebygge med
`bash reproducible.sh /sökväg/till/gradle`. Skriptet bygger två rena kopior
utan byggcache och jämför APK-filerna byte för byte, även med olika tidszoner.
Detta är en kontroll på samma byggvärd; full reproducerbarhet kräver dessutom
jämförelser mellan oberoende byggmiljöer och senare samma signerade utgåva.
CI bygger därför också den osignerade APK-filen separat på Ubuntu 22.04 och
24.04 och kräver att de två artefakterna är byte-identiska.

`bash signing-test.sh build/outputs/apk/release/*-unsigned.apk` skapar en
tillfällig syntetisk testnyckel, signerar samma APK två gånger och kräver
byte-identiska resultat och samma certifikatdigest. En APK signerad med en
andra syntetisk nyckel måste avvisas. Nycklarna raderas när testet avslutas;
provet använder eller ersätter aldrig en distributionsnyckel.


`bash distribution-audit.sh build/outputs/apk/release/*-unsigned.apk`
kontrollerar den faktiska release-APK:n före distribution. Provet kräver
förhandsvisningspaketet och avsedd API-nivå, förbjuder debuggläge,
nätverksbehörighet och klartexttrafik samt avvisar inbäddade klasser från
Google Play Services och Firebase. Det verifierar inte en framtida
distributionsnyckel eller publicerar APK-filen.

Välj Öppna Tjipp och Legitimera mig. Godkänn eller avvisa inloggningen och återvänd till Legitimera för att prova underskrift med demokoden 628419. Kontrollera historiken under Aktivitet. Spärren gäller bara demonstrationen och återställs när demon startas om.

Paketet se.folkidentitet.tjipp.preview saknar nätverksbehörighet. Det kan inte registrera en enhet, utfärda en legitimation eller producera en giltig underskrift. MRZ-tolkningen testas separat och är inte ansluten till kameran.

## Telefonkontroll

Öppna Inställningar → Kontrollera telefonen. Appen frågar Android om
skärmlås, NFC, kameror och StrongBox. Biometritestet skapar en tillfällig
P-256-nyckel i Android Keystore och signerar en slumpmässig engångsutmaning.
Appen begär radering av testnyckeln även vid avbrott och före nästa försök.
Uppgifterna lämnar aldrig telefonen. Testet ger ingen åtkomst till utfärdande.
En lokal kontroll kan inte ersätta serverns validering av en attestkedja.

Kör `EXPECTED_API=35 python3 smoke.py` med en ansluten testemulator och
installerad debug-APK. CI kör provet på rena AOSP-systembilder för API 29 och
35. Testet avbryter om Play Services finns eller om demon har fått
nätverksbehörighet, och kontrollerar sedan navigation, avvisning,
telefoninformation och lås vid bakgrundsläge. NFC, biometrisk signering och
passläsning kräver fysiska prov.

För simulering av vyer och livscykel på API 28, 31, 35 och 36 används
`gradle testDebugUnitTest`. JUnit och Robolectric används endast i tester.
Testa NFC öppnar ett tidsbegränsat läge för ISO-DEP. Det etablerar kontakt
utan att skicka dokumentkommandon. ChipSession testas separat med syntetiska
svar och är inte ansluten till en utfärdare.

När Android återskapar vyn efter exempelvis skärmrotation låses demon. Spärr, historik och väntande förfrågan följer med. Den inmatade demokoden måste anges på nytt.
