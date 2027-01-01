"""Android key attestation for the lab. Trust anchors and status come from the operator, never the phone.

The caller consumes the challenge atomically and checks possession against the returned key.
"""
from dataclasses import dataclass
from datetime import datetime, timezone
from hmac import compare_digest

from cryptography import x509
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from cryptography.x509.verification import Criticality, ExtensionPolicy, PolicyBuilder, Store
from pyasn1.codec.der import decoder, encoder
from pyasn1.type import namedtype, tag, univ

ATTESTATION = x509.ObjectIdentifier("1.3.6.1.4.1.11129.2.1.17")
PROVISIONING = x509.ObjectIdentifier("1.3.6.1.4.1.11129.2.1.30")


@dataclass(frozen=True)
class AndroidPolicy:
    roots: tuple[bytes, ...]
    package: str
    signing_sha256: bytes
    min_version: int
    revoked_serials: frozenset[int]
    status_expires_at: int
    play_signing_sha256: bytes | None = None


# AOSP KeyDescription (https://source.android.com/docs/security/features/keystore/attestation).
# Restrict the schema to tags expected on biometric signing keys. Unknown tags,
# repeated fields, identifiers, and other key profiles are outside this lab.
def _fields(*pairs):
    return namedtype.NamedTypes(*(namedtype.NamedType(name, spec) for name, spec in pairs))


class _Package(univ.Sequence):
    componentType = _fields(("name", univ.OctetString()), ("version", univ.Integer()))


class _App(univ.Sequence):
    componentType = _fields(
        ("packages", univ.SetOf(componentType=_Package())),
        ("digests", univ.SetOf(componentType=univ.OctetString())))


class _Boot(univ.Sequence):
    componentType = _fields(("key", univ.OctetString()), ("locked", univ.Boolean()),
                            ("state", univ.Enumerated()), ("hash", univ.OctetString()))


def _optional(number, name, spec):
    explicit = tag.Tag(tag.tagClassContext, tag.tagFormatConstructed, number)
    return namedtype.OptionalNamedType(name, spec.subtype(explicitTag=explicit))


class _Authorizations(univ.Sequence):
    componentType = namedtype.NamedTypes(
        _optional(1, "purpose", univ.SetOf(componentType=univ.Integer())),
        _optional(2, "algorithm", univ.Integer()),
        _optional(3, "size", univ.Integer()),
        _optional(5, "digest", univ.SetOf(componentType=univ.Integer())),
        _optional(10, "curve", univ.Integer()),
        _optional(303, "rollbackResistance", univ.Null()),
        _optional(400, "activeDateTime", univ.Integer()),
        _optional(401, "originationExpireDateTime", univ.Integer()),
        _optional(402, "usageExpireDateTime", univ.Integer()),
        _optional(504, "authType", univ.Integer()),
        _optional(509, "unlockedDeviceRequired", univ.Null()),
        _optional(701, "created", univ.Integer()),
        _optional(702, "origin", univ.Integer()),
        _optional(704, "boot", _Boot()),
        _optional(705, "osVersion", univ.Integer()),
        _optional(706, "osPatch", univ.Integer()),
        _optional(709, "application", univ.OctetString()),
        _optional(718, "vendorPatch", univ.Integer()),
        _optional(719, "bootPatch", univ.Integer()),
        _optional(724, "moduleHash", univ.OctetString()))


class _KeyDescription(univ.Sequence):
    componentType = _fields(
        ("version", univ.Integer()), ("level", univ.Enumerated()),
        ("keyVersion", univ.Integer()), ("keyLevel", univ.Enumerated()),
        ("challenge", univ.OctetString()), ("uniqueId", univ.OctetString()),
        ("software", _Authorizations()), ("hardware", _Authorizations()))


def _require(condition):
    if not condition:
        raise ValueError("Invalid attestation")


def _parse(data, schema):
    item, trailing = decoder.decode(data, asn1Spec=schema)
    _require(not trailing and encoder.encode(item) == data)
    return item


def _check_description(data, challenge, policy):
    desc = _parse(data, _KeyDescription())
    _require(compare_digest(bytes(desc["challenge"]), challenge) and not desc["uniqueId"])
    _require((int(desc["version"]), int(desc["keyVersion"])) in
             {(3, 4), (4, 41), (100, 100), (200, 200), (300, 300), (400, 400), (500, 500)})
    _require(desc["level"] in (1, 2) and desc["keyLevel"] == desc["level"])
    sw, hw = desc["software"], desc["hardware"]
    _require(not hw["application"].isValue)
    app = _parse(bytes(sw["application"]), _App())
    _require(len(app["packages"]) == 1 and len(app["digests"]) == 1)
    package = app["packages"][0]
    _require(bytes(package["name"]) == policy.package.encode("ascii"))
    _require(int(package["version"]) >= policy.min_version)
    signer = bytes(app["digests"][0])
    _require(compare_digest(signer, policy.signing_sha256) or
             (policy.play_signing_sha256 is not None and compare_digest(signer, policy.play_signing_sha256)))

    # KM_PURPOSE_SIGN, EC, P-256, SHA-256, GENERATED, biometric per operation.
    # NoAuthRequired, AuthTimeout and AllowWhileOnBody are excluded by schema.
    for field in ("purpose", "algorithm", "size", "curve", "digest", "origin", "authType", "boot"):
        _require(hw[field].isValue and not sw[field].isValue)
    _require(list(hw["purpose"]) == [2] and list(hw["digest"]) == [4])
    _require(hw["algorithm"] == 3 and hw["size"] == 256 and hw["curve"] == 1)
    _require(hw["origin"] == 0 and hw["authType"] == 2)
    boot = hw["boot"]
    _require(boot["locked"] and boot["state"] == 0)
    for field in ("key", "hash"):
        _require(len(boot[field]) in (32, 48, 64) and any(bytes(boot[field])))


def _path(chain, policy, now):
    _require(isinstance(chain, (list, tuple)) and 2 <= len(chain) <= 8)
    _require(all(type(c) is bytes and 0 < len(c) <= 16384 for c in chain))
    _require(len(set(chain)) == len(chain) and chain[-1] in policy.roots)
    certs = [x509.load_der_x509_certificate(c) for c in chain]
    # The Android profile does not require the TLS client SAN or AKI.
    ca = ExtensionPolicy.permit_all().require_present(
        x509.BasicConstraints, Criticality.CRITICAL, None)
    instant = datetime.fromtimestamp(now, timezone.utc)
    verifier = (PolicyBuilder().store(Store([certs[-1]]))
                .time(instant).max_chain_depth(6)
                .extension_policies(ca_policy=ca, ee_policy=ExtensionPolicy.permit_all())
                .build_client_verifier())
    _require(verifier.verify(certs[0], certs[1:-1]).chain == certs)
    certs[-1].verify_directly_issued_by(certs[-1])
    for index, cert in enumerate(certs):
        _require(cert.not_valid_before_utc <= instant <= cert.not_valid_after_utc)
        _require(cert.serial_number > 0 and cert.serial_number not in policy.revoked_serials)
        extensions = {e.oid: e for e in cert.extensions}
        # Accept exactly one attested key. A chain extended below it is invalid.
        _require((ATTESTATION in extensions) == (index == 0))
        _require(PROVISIONING not in extensions or index == 1)
        usage = cert.extensions.get_extension_for_class(x509.KeyUsage).value
        if index:
            constraints = cert.extensions.get_extension_for_class(x509.BasicConstraints).value
            _require(usage.key_cert_sign and constraints.ca)
            _require(constraints.path_length is None or constraints.path_length >= index - 1)
        else:
            _require(usage.digital_signature and not usage.key_cert_sign)
            basic = extensions.get(x509.ExtensionOID.BASIC_CONSTRAINTS)
            _require(basic is None or not basic.value.ca)
    return certs[0]


def verify_attestation(chain: list[bytes], challenge: bytes, policy: AndroidPolicy, *, now: int) -> bytes:
    """Return canonical P-256 SPKI DER, or reject the entire submission."""
    try:
        _require(type(challenge) is bytes and len(challenge) == 32)
        _require(isinstance(policy.roots, tuple) and policy.package)
        _require(type(policy.min_version) is int and policy.min_version >= 1)
        _require(type(policy.signing_sha256) is bytes and len(policy.signing_sha256) == 32)
        if policy.play_signing_sha256 is not None:
            _require(type(policy.play_signing_sha256) is bytes and len(policy.play_signing_sha256) == 32
                     and policy.play_signing_sha256 != policy.signing_sha256)
        _require(isinstance(policy.revoked_serials, frozenset))
        _require(all(type(s) is int and s > 0 for s in policy.revoked_serials))
        _require(type(policy.status_expires_at) is int and now < policy.status_expires_at <= now + 86400)
        leaf = _path(chain, policy, now)
        key = leaf.public_key()
        _require(isinstance(key, ec.EllipticCurvePublicKey) and isinstance(key.curve, ec.SECP256R1))
        extension = leaf.extensions.get_extension_for_oid(ATTESTATION)
        _check_description(extension.value.value, challenge, policy)
        return key.public_bytes(Encoding.DER, PublicFormat.SubjectPublicKeyInfo)
    except Exception:
        # Neither certificate details nor parser diagnostics may reach the phone.
        raise ValueError("Invalid Android key attestation") from None
