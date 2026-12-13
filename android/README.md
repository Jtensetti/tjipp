# Tjipp för Android

Lokal demonstration med påhittade uppgifter. Bygg med Java 17, Android SDK 35 och Gradle 8.11.1 i denna katalog.

    bash test.sh
    gradle assembleDebug
    adb install -r build/outputs/apk/debug/*-debug.apk

Välj Öppna Tjipp och Legitimera mig. Godkänn eller avvisa inloggningen och återvänd till Legitimera för att prova underskrift med demokoden 123456. Kontrollera historiken under Aktivitet. Spärren gäller bara demonstrationen och återställs när demon startas om.

Paketet se.folkidentitet.tjipp.preview saknar nätverksbehörighet. Det kan inte registrera en enhet, utfärda en legitimation eller producera en giltig underskrift. MRZ-tolkningen testas separat och är inte ansluten till kameran.
