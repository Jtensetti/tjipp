#!/usr/bin/env python3
"""Prepare F-Droid metadata and an Obtainium import link from one signed release."""
import argparse
import json
import os
from pathlib import Path
import re
import sys
import tempfile
from urllib.parse import quote

import android
import transport

sys.path.insert(0, str(android.PROJECT))
from fdroid import recipe  # noqa: E402

REPOSITORY = 'https://github.com/Jtensetti/tjipp'
VERSION = r'[0-9]+\.[0-9]+\.[0-9]+'


def tagged_commit(version):
    def git(*args):
        return android.capture('git', '-C', transport.ROOT, *args).strip()

    tag = f'refs/tags/android-v{version}^{{commit}}'
    commit = git('rev-parse', '--verify', tag)
    if commit != git('rev-parse', 'HEAD') or git('status', '--porcelain'):
        raise ValueError(f'Check out a clean android-v{version} release')
    return commit


def obtainium_link(digest):
    # GitHub releases have a title. Obtainium falls back to the tag only for untitled releases.
    settings = {
        'includePrereleases': False,
        'filterReleaseTitlesByRegEx': rf'^(?:Tjipp för Android |android-v){VERSION}$',
        'apkFilterRegEx': rf'^tjipp-{VERSION}\.apk$',
        'allowedSigningCertHashes': digest,
    }
    config = {
        'id': android.PACKAGE, 'url': REPOSITORY, 'author': 'Folkidentitet IdP AB', 'name': 'Tjipp',
        # Obtainium stores this field as a JSON string inside the app object.
        'additionalSettings': json.dumps(settings, ensure_ascii=False, separators=(',', ':')),
    }
    return 'obtainium://app/' + quote(json.dumps(config, ensure_ascii=False, separators=(',', ':')), safe='')


def prepare(fingerprint):
    digest = fingerprint.lower().replace(':', '')
    if not re.fullmatch('[a-f0-9]{64}', digest):
        raise ValueError('Expected the direct distribution certificate SHA-256')
    transport.check()
    version, code = android.version()
    commit = tagged_commit(version)
    root = transport.ROOT / '.local/mobile' / f'android-{version}-{code}'
    signed = root / 'signed'
    apk, aab = (signed / f'tjipp-{version}.{ext}' for ext in ('apk', 'aab'))
    if (signed / 'SHA256SUMS').read_text() != android.checksums((apk, aab)):
        raise ValueError('Release artifacts changed after signing')
    android.audit(apk, aab)
    metadata = recipe(android.capture(android.tool('aapt'), 'dump', 'badging', apk),
                      android.capture(android.tool('apksigner'), 'verify', '--print-certs', apk),
                      digest, commit)
    output = root / 'channels'
    if output.exists():
        raise ValueError('Keep previously generated metadata intact')
    with tempfile.TemporaryDirectory(dir=root) as tmp:
        directory = Path(tmp)
        (directory / 'metadata').mkdir()
        (directory / 'metadata' / f'{android.PACKAGE}.yml').write_text(metadata, encoding='utf-8')
        (directory / 'obtainium.txt').write_text(obtainium_link(digest) + '\n', encoding='utf-8')
        directory.rename(output)
    return output


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk-sha256', required=True, help='SHA-256 of the APK signing certificate')
    os.umask(0o077)
    print(prepare(parser.parse_args().apk_sha256))
