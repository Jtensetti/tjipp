# Tjipp för Android

Två byggen:

- **Demo** (`se.folkidentitet.tjipp.preview`, denna katalog): påhittade uppgifter, ingen nätverksbehörighet. Kan inte registrera eller skriva under på riktigt.
- **[Labb](lab/README.md)** (`se.folkidentitet.tjipp.lab`): registrerar mot en privat testserver med Android-nyckelattestering.

## Bygg demon

Java 17 (21 för Robolectric), Android SDK 35, Gradle 8.11.1:

```sh
bash test.sh
gradle assembleDebug
adb install -r build/outputs/apk/debug/*-debug.apk
```

Prova inloggning och underskrift (demokod 628419) under Legitimera. Inställningar → Kontrollera telefonen visar skärmlås, NFC, kameror och StrongBox och provar en tillfällig Keystore-nyckel.

## Releasekontroller

| Skript | Kontroll |
| --- | --- |
| `reproducible.sh GRADLE` | Två rena byggen ger byte-identisk APK. CI jämför också Ubuntu 22.04 mot 24.04. |
| `signing-test.sh APK` | Signering med syntetisk nyckel är deterministisk; fel nyckel avvisas. |
| `distribution-audit.sh APK` | Ingen debug, ingen nätverksbehörighet, ingen klartext, inga Play Services eller Firebase. |
| `EXPECTED_API=35 python3 smoke.py` | Navigation och lås på emulator (AOSP API 29 och 35). |
| `gradle testDebugUnitTest` | Vyer och livscykel på API 28, 31, 35 och 36. |

NFC, biometrisk signering och passläsning kräver fysiska prov.
