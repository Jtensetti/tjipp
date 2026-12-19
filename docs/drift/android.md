# Android i betan

Android-appen registrerar mot samma server som iPhone. Den kräver en
policyfil med Googles attesteringsrötter, releasecertifikatets SHA-256 och en
spärrlista som är högst ett dygn gammal.

## Slå på

1. Hämta Googles rotcertifikat för nyckelattestering från
   [developer.android.com](https://developer.android.com/privacy-and-security/security-key-attestation#root_certificate)
   till en PEM-fil. Jämför fingeravtrycken som skriptet skriver ut med sidan.
2. Skapa policyn i en egen katalog, till exempel `/srv/openid/android/`
   (läge 0700, ägd av tjänsteanvändaren):
   ```sh
   python3 android_status.py init /srv/openid/android/policy.json \
     --roots google-roots.pem --signing-sha256 <releasecertifikatets SHA-256>
   ```
   Filen blir läge 0600. Kommandot hämtar spärrlistan direkt.
3. Montera **katalogen** (inte filen) skrivskyddat i verifieraren och sätt
   `"androidPolicyFile": "/srv/openid/android/policy.json"` i `runtime.json`.
   Servern kräver samtidigt `enrollmentPolicyFile`, `cscaCrl` och skarp
   pose-kontroll. Filen byts atomiskt vid förnyelse; en filmontering skulle
   fortsätta visa den gamla filen.
4. Starta om och kontrollera med `serve.py --config ... --check`.

## Förnya dagligen

Kör med nätåtkomst till `android.googleapis.com`, till exempel med en
systemd-timer på värden:

```sh
docker run --rm --read-only --cap-drop ALL --user 10001:10001 \
  -v /srv/openid/android:/srv/openid/android "$OPENID_BETA_IMAGE_ID" \
  python android_status.py /srv/openid/android/policy.json
```

Servern läser om filen när den ändras. Misslyckas förnyelsen i ett dygn nekas
nya Android-registreringar; befintliga ID påverkas inte. Larma på
avslutskod 2.

## Ny releasenyckel eller ny minsta version

Ändra `signingSha256` eller `minVersion` i policyfilen för hand och kör
förnyelsen. Ett nytt signeringscertifikat innebär att befintliga installationer
inte kan uppdateras; användarna måste installera om och registrera på nytt.

## Prov före skarp användning

På en fysisk telefon: registrering till `PENDING_REVIEW`, aktivering, inloggning
via QR-kod, säkerhetskod, underskrift, fel kod, spärr via spärrtjänsten och
borttagning av spärrad nyckel. Se [fysisk acceptans](fysisk-acceptans.md).
