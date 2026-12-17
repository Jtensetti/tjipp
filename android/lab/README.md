# Tjipp Labb för Android

Registrerar till `PENDING_REVIEW` i en privat testmiljö. Använd testpass och syntetiska identiteter.

## Bygg

```sh
gradle assembleDebug testDebugUnitTest lintDebug
gradle assembleDebug -PlabHost="$HOSTNAME_LAB" -PlabPort=8765 \
  -PlabSpki="$SPKI" -PlabBackupSpki="$BACKUP_SPKI"
```

Utan värd och två SPKI-hashar (ordinarie och reserv) startar inte registreringen.
Servern konfigureras enligt [verification/README.md](../../verification/README.md#androidlabb-testmiljö).
Kopplingskoden (43–128 tecken) anges i appen och byggs aldrig in.

## Prov på telefon

1. Telefonen behöver skärmlås, stark biometri, NFC och frontkamera.
2. Ange koden, läs villkoren och bekräfta nyckel och samtycke med biometri.
3. Ange passnummer och datum och följ [chipstegen](PASSPORT.md).
4. Ta tre bilder i serverns ordning. Appen godtar bara `PENDING_REVIEW` för sin egen nyckel.
5. Under **Test-ID och samtycken**: status, spärr och återkallelse, även efter omstart.
6. Avbryt i varje steg och lägg appen i bakgrunden; inga uppgifter ska ligga kvar.

Telefoner utan hårdvaruattestering kan inte registreras. Avinstallation spärrar inte test-ID:t på servern.
