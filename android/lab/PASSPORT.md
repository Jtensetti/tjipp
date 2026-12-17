# Passläsning i Androidlabbet

Bygg och testa i `android/lab` med `gradle assembleDebug testDebugUnitTest`.
Labbet är separat från offlineappen. Passläsningen kräver Android 9 eller senare,
NFC med ISO-DEP och en konfigurerad privat testmiljö. Använd syntetiska
testhandlingar. Använd inga riktiga personuppgifter i CI.

## Två avläsningar

1. Ange dokumentnummer, födelsedatum och sista giltighetsdag enligt passets
   maskinläsbara zon. Datumen skrivs som ÅÅMMDD. Håll telefonen stilla mot
   testpasset. JMRTD etablerar PACE med uppgifterna och läser SOD, DG1, DG14
   och DG2 med kontroll av meddelandenas MAC. Appen skickar de ursprungliga
   filerna till verifieraren. DG2 innehåller passbilden.
2. Lyft telefonen och håll den åter mot samma handling när appen ber om det.
   Verifieraren styr chippkontrollen. Appen godtar endast de kommandon som
   `ChipSession` tillåter och binder svaren till sessionen och löpnumret.
   En godkänd chippkontroll ger en ny engångsutmaning med tre huvudrörelser.

Båda stegen kräver PACE ECDH-GM med AES och standardparametrar 12–18.
Verifieraren kräver också chipautentisering med DG14. En handling som endast
stöder BAC kan därför inte användas. Fel avbryter försöket utan byte till BAC.
Vid varje steg väntar läsaren högst 45 sekunder på NFC-kontakt och avbryter
kontakten efter 70 sekunder. Serverns tidsgräns gäller även under väntan.

## Prov på fysisk telefon

Kontrollera läsningens båda steg och att felaktiga uppgifter, avbruten kontakt,
byte av testhandling och bakgrundsläge stoppar registreringen. Kontrollera även
försök med NFC avstängt. JVM-testerna använder konstruerade svar och kan inte
verifiera telefonens antenn, tajmning eller mottagning.

## Bibliotek

Gradle hämtar följande bibliotek från Maven Central. Källkoden för varje
bibliotek finns som källarkiv i den länkade versionskatalogen.

| Bibliotek | Licens enligt respektive paket |
|---|---|
| [JMRTD 0.8.11](https://repo.maven.apache.org/maven2/org/jmrtd/jmrtd/0.8.11/) | LGPL-3.0-or-later |
| [SCUBA Smartcards 0.1.2](https://repo.maven.apache.org/maven2/net/sf/scuba/scuba-smartcards/0.1.2/) | LGPL-3.0-or-later |
| [SCUBA Android 0.1.2](https://repo.maven.apache.org/maven2/net/sf/scuba/scuba-sc-android/0.1.2/) | LGPL-3.0-or-later |
| [Bouncy Castle Provider 1.87](https://repo.maven.apache.org/maven2/org/bouncycastle/bcprov-jdk18on/1.87/) och [Utilities 1.87](https://repo.maven.apache.org/maven2/org/bouncycastle/bcutil-jdk18on/1.87/) | MIT, The Legion of the Bouncy Castle Inc. |
| [cert-cvc 1.4.13](https://repo.maven.apache.org/maven2/org/ejbca/cvc/cert-cvc/1.4.13/) | LGPL 2.1 |

Labbet har inget distributionspaket med bibliotekens källkod,
licenstexter och anvisningar för ombyggnad. Förbered och granska detta
innan någon binär distribueras.
