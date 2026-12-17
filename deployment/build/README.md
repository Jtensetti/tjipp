# Bygge och leverans

`Private pilot runtime` bygger Linux/amd64-imagen på en GitHub-hostad Ubuntu 24.04
från `git archive HEAD`. Jobbet har bara läsrätt till repot: inga AWS-, Apple- eller
betanycklar. Betavärden bygger aldrig själv.

Alla baser, paket och modeller är hash-låsta. I CI delar serverjobbet sina
kontrollerade Mavenberoenden med pilotjobbet, som då bygger offline.

## Hämta en kandidat

1. Hela `Assurance checks` inklusive `assurance-gate` ska vara grön för revisionen.
   Ett uppladdat paket betyder inte att allt gick igenom.
2. Hämta `pilot-image-<revision>` från körningen och spara manifestets SHA-256 från
   jobbsammanfattningen separat. Artefakten finns i sju dagar.

Paketet innehåller image, källarkiv, manifest, Pythonpaketlista, protokollresultat
och OS-skanningen (Trivy, CycloneDX, dpkg-lista). Manifestet binder allt till
revision, image-ID och körning.

## Verifiera och importera

Från en granskad checkout av samma revision:

```sh
python3 deployment/image_bundle.py verify --directory /privat/kandidat \
  --expected-revision FULL_COMMIT_SHA --expected-manifest-sha256 SHA256
python3 deployment/image_bundle.py import --directory /privat/kandidat \
  --expected-revision FULL_COMMIT_SHA --expected-manifest-sha256 SHA256
```

Import kräver fritt Docker-utrymme på två gånger imagen plus 512 MiB. Skriptet
nekar fel revision, hash, plattform eller ofullständiga bevis innan Docker ändras,
och startar inga containrar. Kör inte `docker system prune` på betavärden.

## Byta image i betan

Följ [kandidat och återgång](../../docs/drift/releasekandidat.md). Sätt
`OPENID_BETA_IMAGE_ID` till manifestets `sha256:...` och kontrollera Compose först:

```sh
docker compose -f deployment/beta-compose.yaml -f deployment/continuity-compose.yaml \
  config --format json | python3 deployment/image_bundle.py check-beta-compose \
  --image-id "$OPENID_BETA_IMAGE_ID"
```

Kontrollen kräver samma image-ID för alla sex tjänster, skrivskyddad rot, bara
tjänstens egna monteringar under `/srv/openid` och separata processidentiteter
([isolering](../README.md#processer-och-nycklar-i-betan)). Kodmonteringar nekas.
Starta med `up -d --no-build --pull never` och kontrollera sedan:

```sh
python3 deployment/image_bundle.py check-beta --directory /privat/kandidat \
  --expected-revision FULL_COMMIT_SHA --expected-manifest-sha256 SHA256
```

Före bytet: kontrollera registreringspolicy, aktuell CSCA-CRL, ingressens
klientadresshuvud och Landlock på värden.

## Systempaket

`.github/scripts/audit_image_os.py` skannar alla Debianpaket i den byggda imagen
med Trivy ([trivy.lock.json](trivy.lock.json), databas högst 24 timmar gammal).
HIGH eller CRITICAL med rättad version stoppar bygget, utom för paket i
[removed-packages.json](removed-packages.json) vars filer tas bort ur imagen.
Åtgärden är att bygga om på en nyare basimage.

Basen är `python:3.12.16-slim-trixie`, låst i
[python-runtime.lock.json](python-runtime.lock.json), med Debians säkerhetsrättningar
från ett låst snapshot. Python-hjul kommer från
[python-wheels.lock.json](python-wheels.lock.json); pip tas bort efter installation.
Node och Temurin är hash-låsta officiella distributioner.

Härdning i imagen:

- tom `LOCALDOMAIN` (använd fullständiga värdnamn)
- PyTorchs testprogram och FFmpegs videobakände borttagna
- setuid/setgid tas bort (`file_privileges.py`); CI nekar nya privilegierade filer
- `image_surface.py` inventerar kvarvarande filer och komponenter

`sqlite_transition.py` provar att den nya imagen läser ett register och en backup
skapad av den äldre Bookworm-basen.

## Prov

```sh
python3 -m unittest discover -s deployment -p test_image_bundle.py -v
python3 .github/scripts/test_audit_image_os.py -v
```

CI provar dessutom verklig export och återinläsning, start utan nät, bildavkodning
i den byggda imagen och SAML-bryggan som vanlig användare.
