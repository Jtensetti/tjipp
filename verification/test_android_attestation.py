"""Generate throwaway keys and a synthetic CA hierarchy for every test."""
from dataclasses import replace
from datetime import datetime, timedelta, timezone
import unittest

from cryptography import x509
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from pyasn1.codec.der.encoder import encode
from pyasn1.type import univ

import android_attestation as android
from android_attestation import AndroidPolicy, verify_attestation


def _description(challenge, policy):
    app = android._App()
    app["packages"][0]["name"] = policy.package.encode()
    app["packages"][0]["version"] = policy.min_version
    app["digests"][0] = policy.signing_sha256

    record = android._KeyDescription()
    record["version"] = record["keyVersion"] = 300
    record["level"] = record["keyLevel"] = 1
    record["challenge"] = challenge
    record["uniqueId"] = b""
    record["software"]["application"] = encode(app)
    hw = record["hardware"]
    hw["purpose"][0] = 2
    hw["algorithm"] = 3
    hw["size"] = 256
    hw["digest"][0] = 4
    hw["curve"] = 1
    hw["authType"] = 2
    hw["origin"] = 0
    hw["boot"]["key"] = b"K" * 32
    hw["boot"]["hash"] = b"H" * 32
    hw["boot"]["locked"] = True
    hw["boot"]["state"] = 0
    hw["osVersion"] = 150000
    hw["osPatch"] = 202612
    return encode(record)


def fixture(challenge, now, *, mutate=lambda data: data, extra=False, provisioning=False,
            ca=True, curve=ec.SECP256R1()):
    instant = datetime.fromtimestamp(now, timezone.utc)
    root_key = ec.generate_private_key(ec.SECP384R1())
    intermediate = ec.generate_private_key(ec.SECP256R1())
    key = ec.generate_private_key(curve)

    def cert(index, subject_key, signing_key, is_ca, data=None):
        def name(i):
            return x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "Lab " + str(i))])

        builder = (x509.CertificateBuilder().subject_name(name(index)).issuer_name(name(max(1, index - 1)))
                   .public_key(subject_key.public_key()).serial_number(index)
                   .not_valid_before(instant - timedelta(hours=1)).not_valid_after(instant + timedelta(hours=1))
                   .add_extension(x509.KeyUsage(not is_ca, False, False, False, False,
                                                is_ca, is_ca, False, False), critical=True))
        if is_ca:
            builder = builder.add_extension(x509.BasicConstraints(True, 2), critical=True)
        if data is not None:
            builder = builder.add_extension(x509.UnrecognizedExtension(android.ATTESTATION, data), critical=False)
        if index == 1 and provisioning:
            builder = builder.add_extension(x509.UnrecognizedExtension(android.PROVISIONING, b"\xa0"), critical=False)
        return builder.sign(signing_key, hashes.SHA256()).public_bytes(Encoding.DER)

    root = cert(1, root_key, root_key, True)
    policy = AndroidPolicy((root,), "se.folkidentitet.tjipp.lab", b"S" * 32, 1, frozenset(), now + 7200)
    data = _description(challenge, policy)
    issuer = cert(2, intermediate, root_key, ca, data if extra else None)
    leaf = cert(3, key, intermediate, False, mutate(data))
    return policy, [leaf, issuer, root], key


class AttestationTest(unittest.TestCase):
    now = 1780000000
    challenge = b"n" * 32

    def setUp(self):
        self.policy, self.chain, self.key = fixture(self.challenge, self.now)

    def test_valid(self):
        key = verify_attestation(self.chain, self.challenge, self.policy, now=self.now)
        self.assertEqual(self.key.public_key().public_bytes(Encoding.DER, PublicFormat.SubjectPublicKeyInfo), key)

    def test_strongbox(self):
        def strongbox(data):
            record = android._parse(data, android._KeyDescription())
            record["level"] = record["keyLevel"] = 2
            record["version"] = record["keyVersion"] = 500
            return encode(record)

        policy, chain, key = fixture(self.challenge, self.now, mutate=strongbox)
        public = verify_attestation(chain, self.challenge, policy, now=self.now)
        self.assertEqual(public, key.public_key().public_bytes(Encoding.DER, PublicFormat.SubjectPublicKeyInfo))

    def test_challenge_and_app_identity(self):
        for challenge in (b"", b"N" * 32, self.challenge + b"\0"):
            with self.assertRaises(ValueError):
                verify_attestation(self.chain, challenge, self.policy, now=self.now)
        for kwargs in ({"package": self.policy.package + ".preview"}, {"signing_sha256": b"D" * 32},
                       {"min_version": 2}, {"roots": ()}, {"roots": (self.chain[1],)}):
            with self.subTest(field=next(iter(kwargs))), self.assertRaises(ValueError):
                verify_attestation(self.chain, self.challenge, replace(self.policy, **kwargs), now=self.now)

    def test_revocation_and_expiry(self):
        for serial in (1, 2, 3):
            with self.subTest(serial=serial), self.assertRaises(ValueError):
                policy = replace(self.policy, revoked_serials=frozenset({serial}))
                verify_attestation(self.chain, self.challenge, policy, now=self.now)
        for policy in (replace(self.policy, status_expires_at=self.now),
                       replace(self.policy, revoked_serials=None)):
            with self.assertRaises(ValueError):
                verify_attestation(self.chain, self.challenge, policy, now=self.now)
        for offset in (-3601, 3601):
            with self.assertRaises(ValueError):
                verify_attestation(self.chain, self.challenge, self.policy, now=self.now + offset)

    def test_chain_order_bounds_and_signature(self):
        leaf, issuer, root = self.chain
        other = fixture(self.challenge, self.now)[1]
        bad = leaf[:-1] + bytes([leaf[-1] ^ 1])
        for chain in ([], [root], [issuer, leaf, root], [leaf, issuer, issuer, root],
                      [leaf, other[1], root], [bad, issuer, root], [b"\x00" * 16385, root],
                      [other[0], issuer, root], [leaf, root], other, self.chain * 3):
            with self.assertRaises(ValueError):
                verify_attestation(chain, self.challenge, self.policy, now=self.now)

    def test_reject_other_profiles(self):
        for kwargs in ({"extra": True}, {"ca": False}, {"curve": ec.SECP384R1()},
                       {"provisioning": True}, {"mutate": lambda b: None},
                       {"mutate": lambda b: b + b"\0"}, {"mutate": lambda b: b""}):
            policy, chain, _ = fixture(self.challenge, self.now, **kwargs)
            with self.subTest(profile=kwargs), self.assertRaises(ValueError):
                verify_attestation(chain, self.challenge, policy, now=self.now)

    def test_reject_weak_authorizations(self):
        for name, value in (("level", 0), ("keyLevel", 0), ("keyVersion", 400),
                            ("uniqueId", b"identifier"), ("hardware.authType", 1),
                            ("hardware.origin", 2), ("hardware.size", 384), ("hardware.curve", 2),
                            ("hardware.algorithm", 1), ("hardware.boot.state", 1),
                            ("hardware.boot.locked", False), ("hardware.boot.key", b"\x00" * 32),
                            ("software.authType", 2), ("software.origin", 0)):
            def altered(data):
                record = android._parse(data, android._KeyDescription())
                parent = record
                *path, field = name.split(".")
                for step in path:
                    parent = parent[step]
                parent[field] = value
                return encode(record)

            policy, chain, _ = fixture(self.challenge, self.now, mutate=altered)
            with self.subTest(field=name), self.assertRaises(ValueError):
                verify_attestation(chain, self.challenge, policy, now=self.now)

    def test_reject_mixed_profiles(self):
        for field in ("purpose", "digest", "packages", "digests"):
            def mixed(data):
                record = android._parse(data, android._KeyDescription())
                if field in ("purpose", "digest"):
                    record["hardware"][field][1] = 3
                else:
                    app = android._parse(bytes(record["software"]["application"]), android._App())
                    app[field][1] = app[field][0]
                    record["software"]["application"] = encode(app)
                return encode(record)

            policy, chain, _ = fixture(self.challenge, self.now, mutate=mixed)
            with self.subTest(extra=field), self.assertRaises(ValueError):
                verify_attestation(chain, self.challenge, policy, now=self.now)

    def test_reject_timeout_no_auth_missing_auth_and_duplicate_auth(self):
        def changed_auth(replacement):
            def mutate(data):
                # Re-encode both length fields for a valid DER container.
                raw = univ.SequenceOf(componentType=univ.Any())
                record = android._parse(data, raw)
                fields = android._parse(bytes(record[7]), raw)
                changed = raw.clone()
                for value in fields:
                    if bytes(value) == bytes.fromhex("bf837803020102"):  # EXPLICIT [504]
                        if replacement:
                            changed.append(replacement)
                    else:
                        changed.append(value)
                record[7] = encode(changed)
                return encode(record)
            return mutate

        for variant in ("bf837903020102", "bf8377020500", "bf837803020102bf837803020102", ""):
            policy, chain, _ = fixture(self.challenge, self.now, mutate=changed_auth(bytes.fromhex(variant)))
            with self.subTest(variant=variant), self.assertRaises(ValueError):
                verify_attestation(chain, self.challenge, policy, now=self.now)
