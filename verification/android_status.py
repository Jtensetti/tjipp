"""Create or refresh the Android policy file. Refresh daily, e.g. from a timer.

`init` takes Google's attestation roots as a PEM file that the operator downloaded and checked
against developer.android.com, and the release certificate's SHA-256. `refresh` (default) only
replaces the revocation list; roots, signing digest and minimum version are never fetched.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import time
import urllib.request

from android_enrollment import policy_from_bytes
from native import unique_object

STATUS_URL = 'https://android.googleapis.com/attestation/status'
VALID_FOR = 24 * 3600


def revoked_serials(raw):
    """Every listed serial counts: REVOKED and SUSPENDED both stop enrollment."""
    value = json.loads(raw, object_pairs_hook=unique_object)
    entries = value.get('entries') if isinstance(value, dict) else None
    if not isinstance(entries, dict) or len(entries) > 100_000:
        raise ValueError('status list')
    serials = []
    for serial, entry in entries.items():
        if not re.fullmatch('[0-9a-fA-F]{1,40}', serial) or not isinstance(entry, dict) \
                or entry.get('status') not in ('REVOKED', 'SUSPENDED'):
            raise ValueError('status entry')
        serials.append(serial.lower().lstrip('0') or '0')
    return sorted(set(serials))


def roots_from_pem(raw):
    from cryptography import x509
    from cryptography.hazmat.primitives import serialization
    certs = x509.load_pem_x509_certificates(raw)
    if not 1 <= len(certs) <= 8: raise ValueError('roots')
    for cert in certs:
        spki = cert.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
        print(f'{cert.subject.rfc4514_string()}  SPKI SHA-256 {hashlib.sha256(spki).hexdigest()}', file=sys.stderr)
    return [base64.b64encode(c.public_bytes(serialization.Encoding.DER)).decode() for c in certs]


def initial(roots_pem, signing_sha256, min_version):
    if not re.fullmatch('[0-9a-fA-F]{64}', signing_sha256.replace(':', '')): raise ValueError('signing digest')
    return {'roots': roots_from_pem(roots_pem), 'signingSha256': signing_sha256.replace(':', '').lower(),
            'minVersion': min_version, 'revokedSerials': [], 'statusExpiresAt': 0}


def refresh(path, raw_status, now, current=None):
    if current is None: current = json.loads(Path(path).read_bytes(), object_pairs_hook=unique_object)
    current.update(revokedSerials=revoked_serials(raw_status), statusExpiresAt=int(now) + VALID_FOR)
    data = json.dumps(current, indent=1, sort_keys=True).encode()
    policy_from_bytes(data, now=int(now))
    directory = Path(path).parent
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as temp:
        os.chmod(temp.name, 0o600)
        temp.write(data); temp.flush(); os.fsync(temp.fileno())
    os.replace(temp.name, path)


def download():
    with urllib.request.urlopen(STATUS_URL, timeout=30) as response:
        if response.status != 200: raise ValueError('status download')
        raw = response.read(64 * 1024 * 1024 + 1)
    if len(raw) > 64 * 1024 * 1024: raise ValueError('status size')
    return raw


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', nargs='?', choices=['refresh', 'init'], default='refresh')
    parser.add_argument('policy', type=Path)
    parser.add_argument('--roots', type=Path, help='init: PEM with Google attestation roots')
    parser.add_argument('--signing-sha256', help='init: release certificate SHA-256')
    parser.add_argument('--play-signing-sha256', help='init: optional Google Play app signing certificate, not upload key')
    parser.add_argument('--min-version', type=int, default=1)
    args = parser.parse_args()
    if args.command == 'init':
        if args.policy.exists() or not args.roots or not args.signing_sha256: raise ValueError('init arguments')
        start = initial(args.roots.read_bytes(), args.signing_sha256, args.min_version)
        if args.play_signing_sha256:
            start['playSigningSha256'] = args.play_signing_sha256.replace(':', '').lower()
        refresh(args.policy, download(), time.time(), start)
    else:
        refresh(args.policy, download(), time.time())


if __name__ == '__main__':
    try: main()
    except (ValueError, OSError):
        print('Android status was not refreshed. Enrollment stops when the current snapshot expires.', file=sys.stderr)
        raise SystemExit(2)
