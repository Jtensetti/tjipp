"""Internal delegation decision. Call only after authenticating the person.

The source adapter must verify its response before returning Evidence. This
module does not verify identity tokens, signatures or Mina ombud responses.
No default source, HTTP route, cached allowance or age-proof fallback exists.
"""
from dataclasses import dataclass
import math
import secrets
import time


def _name(value):
    return isinstance(value, str) and 0 < len(value) <= 256 and all(32 < ord(c) < 127 for c in value)


def _time(value):
    return type(value) in (int, float) and math.isfinite(value)


@dataclass(frozen=True)
class AuthenticatedPerson:
    subject: str
    authenticated_at: float
    expires_at: float


@dataclass(frozen=True)
class Request:
    id: str
    subject: str
    principal: str
    audience: str
    permission: str


@dataclass(frozen=True)
class Evidence:
    request: Request
    source: str
    grant_id: str
    active: bool
    checked_at: float
    valid_from: float
    valid_until: float


@dataclass(frozen=True)
class Decision:
    allowed: bool
    reason: str


class DelegationPolicy:
    def __init__(self, *, audience, source, permissions, resolve, clock=time.time,
                 max_auth_age=300, max_evidence_age=30):
        if (not _name(audience) or not _name(source) or not isinstance(permissions, (set, frozenset)) or
                not permissions or any(not _name(p) for p in permissions) or not callable(resolve) or
                not callable(clock) or not _time(max_auth_age) or not 0 < max_auth_age <= 300 or
                not _time(max_evidence_age) or not 0 < max_evidence_age <= 30):
            raise ValueError('invalid delegation policy')
        self.audience, self.source, self.permissions = audience, source, frozenset(permissions)
        self.resolve, self.clock = resolve, clock
        self.max_auth_age, self.max_evidence_age = max_auth_age, max_evidence_age

    def _authenticated(self, person, now):
        return (isinstance(person, AuthenticatedPerson) and _name(person.subject) and
                _time(person.authenticated_at) and _time(person.expires_at) and _time(now) and
                0 <= now - person.authenticated_at < self.max_auth_age and now < person.expires_at)

    def decide(self, person, *, principal, permission):
        started = self.clock()
        if not self._authenticated(person, started):
            return Decision(False, 'authentication_required')
        if not _name(principal) or not _name(permission) or permission not in self.permissions:
            return Decision(False, 'invalid_request')
        request = Request(secrets.token_urlsafe(32), person.subject, principal, self.audience, permission)
        try:
            evidence = self.resolve(request)
        except Exception:
            return Decision(False, 'source_unavailable')
        now = self.clock()
        if not self._authenticated(person, now) or now < started:
            return Decision(False, 'authentication_required')
        if (not isinstance(evidence, Evidence) or evidence.request != request or
                evidence.source != self.source or not _name(evidence.grant_id)):
            return Decision(False, 'unbound_evidence')
        if evidence.active is not True:
            return Decision(False, 'inactive_grant')
        if (not all(_time(t) for t in (evidence.checked_at, evidence.valid_from, evidence.valid_until)) or
                not started <= evidence.checked_at <= now or
                not 0 <= now - evidence.checked_at < self.max_evidence_age or
                not evidence.valid_from <= evidence.checked_at <= now < evidence.valid_until):
            return Decision(False, 'expired_evidence')
        return Decision(True, 'active_grant')
