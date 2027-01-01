"""Android enrollment with hardware key attestation. Roots and revocation status come from the operator."""
import base64
import hashlib
import json
import os
import re
import secrets
import time

from cryptography import x509
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from android_attestation import AndroidPolicy, verify_attestation
from native import unique_object

PACKAGE = 'se.folkidentitet.tjipp'


def decode(value, maximum):
    if not isinstance(value, str) or not 1 <= len(value) <= 4*((maximum+2)//3):
        raise ValueError('binary field length')
    data = base64.b64decode(value, validate=True)
    if len(data) > maximum or base64.b64encode(data).decode('ascii') != value:
        raise ValueError('binary field encoding')
    return data


def policy_from_bytes(raw, *, now=None):
    """Operator snapshot. Never use client-supplied roots."""
    now = int(time.time()) if now is None else now
    value = json.loads(raw, object_pairs_hook=unique_object)
    fields = {'roots', 'signingSha256', 'minVersion', 'revokedSerials', 'statusExpiresAt'}
    if not isinstance(value, dict) or set(value) not in (fields, fields | {'playSigningSha256'}):
        raise ValueError('Android policy fields')
    if (not isinstance(value['roots'], list) or not 1 <= len(value['roots']) <= 8
            or not isinstance(value['signingSha256'], str)
            or not re.fullmatch('[a-fA-F0-9]{64}', value['signingSha256'])
            or type(value['minVersion']) is not int or value['minVersion'] < 1
            or not isinstance(value['revokedSerials'], list)
            or any(not isinstance(s, str) or not re.fullmatch('[a-fA-F0-9]{1,40}', s)
                   for s in value['revokedSerials'])
            or type(value['statusExpiresAt']) is not int
            or not now < value['statusExpiresAt'] <= now + 86400):
        raise ValueError('Android policy')
    play = None
    if 'playSigningSha256' in value:
        digest = value['playSigningSha256']
        if (not isinstance(digest, str) or not re.fullmatch('[a-fA-F0-9]{64}', digest)
                or digest.lower() == value['signingSha256'].lower()):
            raise ValueError('distinct Play signing certificate required')
        play = bytes.fromhex(digest)
    roots = tuple(decode(r, 16384) for r in value['roots'])
    for root in roots:
        x509.load_der_x509_certificate(root)
    return AndroidPolicy(roots=roots, package=PACKAGE, play_signing_sha256=play,
        signing_sha256=bytes.fromhex(value['signingSha256']), min_version=value['minVersion'],
        revoked_serials=frozenset(int(s, 16) for s in value['revokedSerials']),
        status_expires_at=value['statusExpiresAt'])


def verify_signature(key, signature, message):
    try:
        key.verify(decode(signature, 72), message, ec.ECDSA(hashes.SHA256()))
    except InvalidSignature:
        raise ValueError('Android signature') from None


class PolicyFile:
    """Rereads the operator file when it changes, so a daily status refresh needs no restart."""
    def __init__(self, path, *, clock=time.time):
        self.path, self.clock, self.stamp, self.policy = path, clock, None, None

    def current(self):
        info = os.stat(self.path)
        if info.st_mode & 0o077: raise ValueError('Android policy file must be private')
        stamp = (info.st_mtime_ns, info.st_size, info.st_ino)
        if stamp != self.stamp:
            with open(self.path, 'rb') as handle: raw = handle.read(8*1024*1024 + 1)
            self.policy, self.stamp = policy_from_bytes(raw, now=int(self.clock())), stamp
        if self.clock() >= self.policy.status_expires_at: raise ValueError('Android status snapshot expired')
        return self.policy


def register(request, pending, policy, now):
    """Check the attested key and its proof of possession. Returns the key for later phase signatures."""
    if set(request) != {'id', 'platform', 'certificateChain', 'devicePublicKey', 'proof'} or request['platform'] != 'android':
        raise ValueError('Android request')
    chain = request['certificateChain']
    if not isinstance(chain, list) or not 2 <= len(chain) <= 8:
        raise ValueError('Android certificate count')
    challenge = pending['challenge'].encode('utf-8')
    spki = verify_attestation([decode(c, 16384) for c in chain], hashlib.sha256(challenge).digest(), policy, now=now)
    if not secrets.compare_digest(spki, decode(request['devicePublicKey'], 91)):
        raise ValueError('Android key binding')
    key = serialization.load_der_public_key(spki)
    if not isinstance(key, ec.EllipticCurvePublicKey) or not isinstance(key.curve, ec.SECP256R1):
        raise ValueError('Android key type')
    verify_signature(key, request['proof'], challenge)
    return key
