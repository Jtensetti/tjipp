"""Private, explicitly selected Android lab. No Apple fallback or public admission."""
import base64
import hashlib
import json
import re
import secrets
import time

from cryptography import x509
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from android_attestation import AndroidPolicy, verify_attestation
from native import NativeSessions, session_operation, unique_object


def decode(value, maximum):
    if not isinstance(value, str) or not 1 <= len(value) <= 4*((maximum+2)//3):
        raise ValueError('binary field length')
    data = base64.b64decode(value, validate=True)
    if len(data) > maximum or base64.b64encode(data).decode('ascii') != value:
        raise ValueError('binary field encoding')
    return data


def policy_from_bytes(raw, *, now=None):
    """Operator snapshot, loaded before the lab opens. Never use client-supplied roots."""
    now = int(time.time()) if now is None else now
    value = json.loads(raw, object_pairs_hook=unique_object)
    fields = {'roots', 'signingSha256', 'minVersion', 'revokedSerials', 'statusExpiresAt'}
    if not isinstance(value, dict) or set(value) != fields:
        raise ValueError('Android lab policy fields')
    if (not isinstance(value['roots'], list) or not 1 <= len(value['roots']) <= 8
            or not isinstance(value['signingSha256'], str)
            or not re.fullmatch('[a-fA-F0-9]{64}', value['signingSha256'])
            or type(value['minVersion']) is not int or value['minVersion'] < 1
            or not isinstance(value['revokedSerials'], list)
            or any(not isinstance(s, str) or not re.fullmatch('[a-fA-F0-9]{1,40}', s)
                   for s in value['revokedSerials'])
            or type(value['statusExpiresAt']) is not int
            or not now < value['statusExpiresAt'] <= now + 86400):
        raise ValueError('Android lab policy')
    roots = tuple(decode(r, 16384) for r in value['roots'])
    for root in roots:
        x509.load_der_x509_certificate(root)
    return AndroidPolicy(roots=roots, package='se.folkidentitet.tjipp.lab',
        signing_sha256=bytes.fromhex(value['signingSha256']), min_version=value['minVersion'],
        revoked_serials=frozenset(int(s, 16) for s in value['revokedSerials']),
        status_expires_at=value['statusExpiresAt'])


def verify_signature(key, signature, message):
    try:
        key.verify(decode(signature, 72), message, ec.ECDSA(hashes.SHA256()))
    except InvalidSignature:
        raise ValueError('Android signature') from None


class AndroidLabSessions(NativeSessions):
    attestation_flag = 'androidKeyAttestation'

    def __init__(self, policy, passport, matcher, pad, **kwargs):
        wallet = kwargs.get('wallet')
        if (not isinstance(policy, AndroidPolicy) or wallet is None or wallet.test_beta
                or kwargs.get('pose_enforced', True) is not True):
            raise ValueError('private Android lab required')
        self.android_policy = policy
        super().__init__(None, passport, matcher, pad, **kwargs)

    @session_operation
    def register(self, request):
        ident = request.get('id')
        pending = self.current(ident, 'attestation')
        self.pending.pop(ident)
        if (self.enrollment_policy is None or set(request) != {
                'id', 'platform', 'certificateChain', 'devicePublicKey', 'proof'}
                or request['platform'] != 'android'):
            raise ValueError('Android lab request')
        self.enrollment_policy.require_current()
        chain = request['certificateChain']
        if not isinstance(chain, list) or not 2 <= len(chain) <= 8:
            raise ValueError('Android certificate count')
        challenge = pending.pop('challenge').encode('utf-8')
        spki = verify_attestation([decode(c, 16384) for c in chain],
            hashlib.sha256(challenge).digest(), self.android_policy, now=int(self.wall_clock()))
        if not secrets.compare_digest(spki, decode(request['devicePublicKey'], 91)):
            raise ValueError('Android key binding')
        key = serialization.load_der_public_key(spki)
        if not isinstance(key, ec.EllipticCurvePublicKey) or not isinstance(key.curve, ec.SECP256R1):
            raise ValueError('Android key type')
        verify_signature(key, request['proof'], challenge)
        pending.update(phase='consent', publicKey=request['devicePublicKey'],
                       androidKey=key, nonce=secrets.token_urlsafe(32))
        self.keep(ident, pending)
        return {'id': ident, 'nonce': pending['nonce']}

    def live(self, pending):
        super().live(pending)
        if self.wall_clock() >= self.android_policy.status_expires_at:
            raise ValueError('Android revocation snapshot expired')

    def verify_assertion(self, request, pending, raw):
        # Android has no App Attest counter. NativeSessions consumes each phase and
        # checks id and the new nonce inside these exact bytes before advancing.
        self.live(pending)
        verify_signature(pending['androidKey'], request['assertion'], raw)

    def signed(self, request, pending, limit):
        data = super().signed(request, pending, limit)
        if pending['phase'] in ('consent', 'document') and data.get('devicePublicKey') != pending['publicKey']:
            raise ValueError('Android attested key substitution')
        return data
