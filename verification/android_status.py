"""Refresh the Android policy file from Google's attestation status list. Run daily, e.g. from a timer.

The roots, signing digest and minimum version come from the existing file and are never fetched.
"""
import argparse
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


def refresh(path, raw_status, now):
    current = json.loads(Path(path).read_bytes(), object_pairs_hook=unique_object)
    current.update(revokedSerials=revoked_serials(raw_status), statusExpiresAt=int(now) + VALID_FOR)
    data = json.dumps(current, indent=1, sort_keys=True).encode()
    policy_from_bytes(data, now=int(now))
    directory = Path(path).parent
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as temp:
        os.chmod(temp.name, 0o600)
        temp.write(data); temp.flush(); os.fsync(temp.fileno())
    os.replace(temp.name, path)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('policy', type=Path)
    args = parser.parse_args()
    with urllib.request.urlopen(STATUS_URL, timeout=30) as response:
        if response.status != 200: raise ValueError('status download')
        raw = response.read(64 * 1024 * 1024 + 1)
    if len(raw) > 64 * 1024 * 1024: raise ValueError('status size')
    refresh(args.policy, raw, time.time())


if __name__ == '__main__':
    try: main()
    except (ValueError, OSError):
        print('Android status was not refreshed. Enrollment stops when the current snapshot expires.', file=sys.stderr)
        raise SystemExit(2)
