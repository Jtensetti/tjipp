"""Print metadata/se.folkidentitet.tjipp.yml for an fdroiddata merge request.

F-Droid rebuilds the APK from the tagged commit; when it matches the signed APK on the
GitHub release byte for byte (apart from the signature), it publishes our signed APK.
"""
import argparse
import re
import subprocess

PACKAGE = 'se.folkidentitet.tjipp'


def recipe(badging, certificates, fingerprint, commit):
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='(\d+\.\d+\.\d+)'", badging, re.M)
    signers = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$', certificates, re.M)
    if not match or match[1] != PACKAGE or 'application-debuggable' in badging:
        raise ValueError('Expected the release package')
    if [s.lower() for s in signers] != [fingerprint.lower()]:
        raise ValueError('Unexpected signer')
    if not re.fullmatch('[a-f0-9]{40}', commit):
        raise ValueError('Use the full commit of the release tag')
    code, version = int(match[2]), match[3]
    return f"""Categories:
  - Security
License: EUPL-1.2
WebSite: https://folkidentitet.se
SourceCode: https://github.com/Jtensetti/tjipp
IssueTracker: https://github.com/Jtensetti/tjipp/issues

AutoName: Tjipp

RepoType: git
Repo: https://github.com/Jtensetti/tjipp.git
Binaries: https://github.com/Jtensetti/tjipp/releases/download/android-v%v/tjipp-%v.apk

Builds:
  - versionName: '{version}'
    versionCode: {code}
    commit: '{commit}'
    subdir: android
    gradle:
      - yes

AllowedAPKSigningKeys: '{fingerprint.lower()}'

AutoUpdateMode: Version android-v%v
UpdateCheckMode: Tags ^android-v
CurrentVersion: '{version}'
CurrentVersionCode: {code}
"""


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', help='The signed APK from the GitHub release')
    parser.add_argument('--fingerprint', required=True, help='Signing certificate SHA-256')
    parser.add_argument('--commit', required=True)
    args = parser.parse_args()
    run = lambda *a: subprocess.check_output(a, text=True)
    print(recipe(run('aapt', 'dump', 'badging', args.apk),
                 run('apksigner', 'verify', '--print-certs', args.apk), args.fingerprint, args.commit), end='')
