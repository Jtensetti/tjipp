"""Private, single-worker in-person checks. No QR or reader state survives restart."""
import base64
from dataclasses import dataclass, replace
from datetime import date, datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import secrets
import subprocess

from image_input import validate_encoded_image
from ipc_support import request as ipc_request
from native import unique_object
import meeting_store

PURPOSE = 'Dela namn och ansiktsbild för id-kontroll på plats'
ACTIONS = ('meeting-open', 'meeting-status', 'meeting-share', 'meeting-cancel', 'meeting-delete')
ROUTES = ('/meeting/claim', '/meeting/collect')
HEX = re.compile('[0-9a-f]{64}')


def encode(value):
    return base64.b64encode(json.dumps(value, separators=(',', ':'), allow_nan=False).encode()).decode()


def crypto(operation, **fields):
    result = subprocess.run(['node', str(Path(__file__).with_name('meeting-crypto.mjs'))],
        input=json.dumps(dict(operation=operation, **fields)).encode(), stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL, timeout=5)
    if result.returncode or not result.stdout:
        raise ValueError('meeting cryptography unavailable')
    return result.stdout.decode('ascii')


def check_age(value, now):
    if not isinstance(value, str) or not re.fullmatch('[0-9]{4}-[0-9]{2}-[0-9]{2}', value):
        raise ValueError('photo date')
    taken = date.fromisoformat(value)
    today = datetime.fromtimestamp(now, timezone.utc).date()
    if taken > today:
        raise ValueError('future photo')
    try:
        anniversary = taken.replace(year=taken.year+5)
    except ValueError:  # 29 February
        anniversary = date(taken.year+5, 2, 28)
    if today > anniversary:
        raise ValueError('photo expired')


@dataclass(frozen=True)
class Session:
    credential: str
    version: str
    expires: int
    audience: str = ''
    nonce: str = ''
    code: str = ''
    approved: bool = False


class Meetings:
    def __init__(self, wallet, config, pairing):
        if (wallet.test_beta or wallet.test_beta_deadline or not isinstance(config, dict) or
                set(config) != {'signer', 'anchor', 'evidenceSocket', 'readers'} or
                not isinstance(config['evidenceSocket'], str) or
                not Path(config['evidenceSocket']).is_absolute() or
                not isinstance(config['readers'], list) or not 1 <= len(config['readers']) <= 128):
            raise ValueError('private meeting configuration required')
        self.wallet = wallet
        self.signer, self.anchor = config['signer'], config['anchor']
        crypto('check', signer=self.signer, anchor=self.anchor)
        self.socket = config['evidenceSocket']
        self.sessions = {}
        self.readers = {}
        for reader in config['readers']:
            if (not isinstance(reader, dict) or set(reader) != {'audience', 'name', 'secret'} or
                    any(not isinstance(value, str) for value in reader.values())):
                raise ValueError('reader configuration')
            audience, name, token = reader['audience'], reader['name'], reader['secret']
            if (not re.fullmatch('[a-z0-9][a-z0-9_-]{0,62}', audience) or
                    not re.fullmatch(r"[A-Za-zÅÄÖåäöÉé0-9][A-Za-zÅÄÖåäöÉé0-9 .&'()-]{0,99}", name) or
                    name != name.strip() or not re.fullmatch('[A-Za-z0-9_-]{43,128}', token) or
                    token == pairing or audience in self.readers or
                    any(token == t or name.casefold() == n.casefold() for n, t in self.readers.values())):
                raise ValueError('invalid or ambiguous reader')
            self.readers[audience] = name, token
        with wallet.transaction() as db:
            meeting_store.install(db)

    def authenticate(self, header):
        if isinstance(header, str) and header.isascii() and len(header) <= 135:
            for audience, (_, secret) in self.readers.items():
                if secrets.compare_digest(header, 'Bearer '+secret):
                    return audience
        return None

    def evidence(self, credential, document, read_at):
        """Only after server chip authentication, face and PAD. No client-supplied dates."""
        now = int(self.wallet.clock())
        document.require_current_revocation(now)
        validate_encoded_image(document.portrait)
        if not now-300 <= read_at <= now:
            raise ValueError('reading expired')
        query = {'type': 'tjipp-photo-proof-v1', 'origin': self.wallet.origin,
                 'credentialId': credential, 'readAt': read_at, 'nonce': secrets.token_hex(32),
                 'identityDigest': hashlib.sha256(json.dumps(document.identity, sort_keys=True,
                    separators=(',', ':')).encode()).hexdigest(),
                 'portraitDigest': hashlib.sha256(document.portrait).hexdigest()}
        proof = ipc_request(self.socket, query)
        self.verify_evidence(proof, query, int(self.wallet.clock()))
        return {'proof': proof, 'query': query}

    def verified_fields(self, proof, query, extra):
        if not isinstance(proof, dict):
            raise ValueError('missing photo evidence')
        if (set(proof) != {'payload', 'signature'} or not isinstance(proof['payload'], str)
                or not isinstance(proof['signature'], str) or len(proof['payload']) > 8192):
            raise ValueError('photo evidence')
        crypto('verify', anchor=self.anchor, **proof)
        fields = json.loads(base64.b64decode(proof['payload'], validate=True), object_pairs_hook=unique_object)
        if (not isinstance(fields, dict) or set(fields) != set(query) | {'level', 'validUntil'} | extra
                or any(type(fields[k]) is not type(v) or fields[k] != v for k, v in query.items())
                or type(fields['level']) is not int or fields['level'] not in (3, 4)
                or type(fields['validUntil']) is not int or
                not self.wallet.clock() < fields['validUntil'] <= 253402300799):
            raise ValueError('unbound or expired evidence')
        return fields

    def verify_evidence(self, proof, query, now):
        fields = self.verified_fields(proof, query, {'photoDate', 'identifiedAt', 'reference'})
        if (type(fields['identifiedAt']) is not int
                or not query['readAt']-300 <= fields['identifiedAt'] <= min(now, query['readAt']+300)
                or not isinstance(fields['reference'], str) or not HEX.fullmatch(fields['reference'])):
            raise ValueError('unbound or expired photo evidence')
        check_age(fields['photoDate'], query['readAt'])
        check_age(fields['photoDate'], now)
        return fields

    def _current(self, db, ident, version=None, *, include_image=False):
        profile = self.wallet.verified_profile(db, ident)
        if version is not None and version != profile['version']:
            raise ValueError('profile changed')
        if include_image:
            original, meta = meeting_store.load(db, self.wallet.vault, profile)
        else:
            original = None
            meta = meeting_store.describe(db, self.wallet.vault, profile)
        query = meta['query']
        if (query['credentialId'] != ident or query['origin'] != self.wallet.origin
                or query['type'] != 'tjipp-photo-proof-v1' or
                original is not None and hashlib.sha256(original).hexdigest() != query['portraitDigest']):
            raise ValueError('photo binding')
        fields = self.verify_evidence(meta['proof'], query, int(self.wallet.clock()))
        return profile, fields, original

    def _session(self, key, ident=None):
        session = self.sessions.get(key)
        if (not session or session.expires <= self.wallet.clock()
                or ident is not None and ident != session.credential):
            raise ValueError('meeting unavailable')
        return session

    def disclosure(self, key, session):
        if not session.audience or session.approved:
            raise ValueError('no pending reader')
        return {'id': key, 'expiresAt': session.expires, 'code': session.code,
                'relyingParty': self.readers[session.audience][0], 'purpose': PURPOSE}

    def challenge(self, db, ident, action, key):
        if action in ('meeting-open', 'meeting-delete'):
            if key is not None: raise ValueError('unexpected meeting id')
            if action == 'meeting-open': self.wallet.verified_profile(db, ident)
            return None
        if not isinstance(key, str) or not HEX.fullmatch(key): raise ValueError('meeting id')
        session = self._session(key, ident)
        if action == 'meeting-share':
            self.wallet.verified_profile(db, ident)
            return self.disclosure(key, session)
        return None

    def forget(self, ident):
        self.sessions = {key:s for key,s in self.sessions.items()
                         if s.credential != ident and s.expires > self.wallet.clock()}

    def apply(self, db, payload):
        """Caller holds wallet lock through commit. Publish any new state only after commit."""
        action, ident, key = payload['action'], payload['credentialId'], payload['requestId']
        if action == 'meeting-delete':
            meeting_store.remove(db, ident)
            self.forget(ident)
            return None, None
        if action == 'meeting-open':
            profile, fields, _ = self._current(db, ident)
            self.forget(ident)
            if len(self.sessions) >= 512: raise ValueError('meeting capacity')
            key = secrets.token_hex(32)
            expires = min(int(self.wallet.clock())+90, fields['validUntil'], profile['document_expires'],
                          self.wallet.active(db, ident)['expires'])
            return {'id': key, 'expiresAt': expires}, (key, Session(ident, profile['version'], expires))
        session = self._session(key, ident)
        if action == 'meeting-cancel':
            del self.sessions[key]
            return None, None
        profile = self.wallet.verified_profile(db, ident)
        if session.version != profile['version'] or not meeting_store.exists(db, ident) or session.approved:
            raise ValueError('meeting unavailable')
        if action == 'meeting-status':
            status = {'id': key, 'expiresAt': session.expires}
            if session.audience: status['request'] = self.disclosure(key, session)
            return status, None
        if action != 'meeting-share': raise ValueError('meeting action')
        details = self.disclosure(key, session)
        if any(payload[k] != details[k] for k in ('code', 'purpose', 'relyingParty')):
            raise ValueError('reader changed')
        self._current(db, ident, session.version)
        self._session(key, ident)
        self.wallet.event(db, ident, 'MEETING_APPROVED')
        return None, (key, replace(session, approved=True))

    def reader(self, route, audience, request):
        if (route not in ROUTES or audience not in self.readers or set(request) != {'id','nonce'}
                or any(not isinstance(v, str) or not HEX.fullmatch(v) for v in request.values())):
            raise ValueError('reader request')
        key, nonce = request['id'], request['nonce']
        with self.wallet.lock, self.wallet.transaction() as db:
            session = self._session(key)
            ident = session.credential
            profile = self.wallet.verified_profile(db, ident)
            if profile['version'] != session.version or not meeting_store.exists(db, ident):
                raise ValueError('meeting unavailable')
            if route == '/meeting/claim':
                if session.audience: raise ValueError('already claimed')
                code = f'{secrets.randbelow(1000000):06d}'
                self.sessions[key] = replace(session, audience=audience, nonce=nonce, code=code)
                return {'code': code, 'expiresAt': session.expires}
            if session.audience != audience or not secrets.compare_digest(session.nonce, nonce):
                raise ValueError('reader binding')
            if not session.approved:
                return {'state': 'PENDING'}
            # Consume before the independent issuance check. Never block revocation on IPC.
            del self.sessions[key]
        query = {'type':'tjipp-credential-proof-v1', 'origin':self.wallet.origin,
                 'credentialId':ident, 'profileVersion':session.version, 'nonce':secrets.token_hex(32)}
        issuance = self.verified_fields(ipc_request(self.socket, query), query, set())
        with self.wallet.transaction() as db:
            profile, evidence, portrait = self._current(db, ident, session.version, include_image=True)
            identity = self.wallet.vault.crypt('open', ident, profile['person'], json.loads(profile['sealed']))
            now = int(self.wallet.clock())
            expires = min(now+30, session.expires, evidence['validUntil'], issuance['validUntil'], profile['document_expires'],
                          self.wallet.active(db, ident)['expires'])
            if now >= expires: raise ValueError('meeting expired')
            payload = encode({'type':'tjipp-meeting-v1', 'issuer':self.wallet.origin, 'audience':audience,
                'id':key, 'nonce':nonce, 'code':session.code, 'issuedAt':now, 'expiresAt':expires,
                'displayName':identity['displayName'], 'photoDate':evidence['photoDate'],
                'mimeType':'image/jpeg' if portrait.startswith(b'\xff\xd8\xff') else 'image/jp2',
                'portrait':base64.b64encode(portrait).decode()})
            signature = crypto('sign', signer=self.signer, payload=payload)
            self.wallet.verified_profile(db, ident)
            now = self.wallet.clock()
            if now >= expires: raise ValueError('meeting expired')
            check_age(evidence['photoDate'], now)
            self.wallet.event(db, ident, 'MEETING_SHARED')
            return {'state':'READY', 'payload':payload, 'signature':signature}
