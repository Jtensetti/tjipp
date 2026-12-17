"""Optional storage of authenticated chip portraits, separate from wallet snapshots.

The caller supplies the current profile inside a wallet transaction and owns the
proofing, release and consent decisions. Never transcode the original image here.
"""
import base64
import hashlib
import hmac
import json
import secrets

# Stay below both the vault's IPC bound and the crypto worker's JSON input limit,
# including base64 expansion of both plaintext and ciphertext.
CHUNK = 32 * 1024
MAX_IMAGE = 2_000_000
MAX_SEALED = 4 * 1024 * 1024


def install(db):
    db.execute('''CREATE TABLE IF NOT EXISTS meeting_portraits (
        credential TEXT PRIMARY KEY NOT NULL REFERENCES profiles(credential) ON DELETE CASCADE,
        sealed TEXT NOT NULL)''')


def _installed(db):
    return db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='meeting_portraits'").fetchone() is not None


def exists(db, ident):
    return _installed(db) and db.execute(
        'SELECT 1 FROM meeting_portraits WHERE credential=?', (ident,)).fetchone() is not None


def remove(db, ident):
    if _installed(db):
        db.execute('DELETE FROM meeting_portraits WHERE credential=?', (ident,))


def _context(profile):
    fields = [profile[key] for key in ('credential', 'person', 'version')]
    if not all(isinstance(value, str) and 1 <= len(value) <= 128 for value in fields):
        raise ValueError('invalid portrait binding')
    return 'meeting-v1:' + hashlib.sha256(json.dumps(fields, separators=(',', ':')).encode()).hexdigest()


def store(db, vault, profile, portrait: bytes, metadata: dict):
    context = _context(profile)
    if type(portrait) is not bytes or not 1 <= len(portrait) <= MAX_IMAGE:
        raise ValueError('invalid portrait size')
    if type(metadata) is not dict or len(json.dumps(metadata, allow_nan=False)) > 16384:
        raise ValueError('invalid portrait metadata')
    ident = profile['credential']
    record = secrets.token_hex(16)
    header = vault.crypt('seal', ident, context, {
        'record': record, 'metadata': metadata, 'size': len(portrait),
        'sha256': hashlib.sha256(portrait).hexdigest()})
    chunks = []
    for index, offset in enumerate(range(0, len(portrait), CHUNK)):
        part = base64.b64encode(portrait[offset:offset+CHUNK]).decode('ascii')
        chunks.append(vault.crypt('seal', ident, f'{context}:{record}:{index}', {'bytes': part}))
    sealed = json.dumps({'header': header, 'chunks': chunks}, separators=(',', ':'))
    if len(sealed) > MAX_SEALED:
        raise ValueError('encrypted portrait size')
    inserted = db.execute('''INSERT INTO meeting_portraits (credential,sealed)
        SELECT credential,? FROM profiles WHERE credential=? AND person=? AND version=?
        ON CONFLICT(credential) DO NOTHING''',
        (sealed, ident, profile['person'], profile['version']))
    if inserted.rowcount != 1:
        raise ValueError('portrait already registered or profile changed')


def _read(db, vault, profile):
    context = _context(profile)
    row = db.execute('''SELECT m.sealed FROM meeting_portraits m JOIN profiles p USING (credential)
        WHERE p.credential=? AND p.person=? AND p.version=?
        AND typeof(m.sealed)='text' AND length(CAST(m.sealed AS BLOB)) BETWEEN 1 AND ?''',
        (profile['credential'], profile['person'], profile['version'], MAX_SEALED)).fetchone()
    if row is None:
        raise ValueError('portrait unavailable')
    envelope = json.loads(row[0])
    if (type(envelope) is not dict or set(envelope) != {'header', 'chunks'}
            or type(envelope['header']) is not dict or type(envelope['chunks']) is not list):
        raise ValueError('portrait format')
    header = vault.crypt('open', profile['credential'], context, envelope['header'])
    if (type(header) is not dict or set(header) != {'record', 'metadata', 'size', 'sha256'}
            or type(header['metadata']) is not dict or type(header['size']) is not int
            or not 1 <= header['size'] <= MAX_IMAGE or not isinstance(header['record'], str)
            or len(header['record']) != 32 or not isinstance(header['sha256'], str)
            or len(header['sha256']) != 64 or len(envelope['chunks']) != (header['size'] + CHUNK-1)//CHUNK):
        raise ValueError('portrait manifest')
    return header, envelope['chunks'], context


def describe(db, vault, profile):
    header, _, _ = _read(db, vault, profile)
    return header['metadata']


def load(db, vault, profile):
    header, chunks, context = _read(db, vault, profile)
    result = bytearray()
    for index, sealed in enumerate(chunks):
        if type(sealed) is not dict:
            raise ValueError('portrait chunk')
        aad = f"{context}:{header['record']}:{index}"
        part = vault.crypt('open', profile['credential'], aad, sealed)
        if type(part) is not dict or not isinstance(part.get('bytes'), str):
            raise ValueError('portrait chunk format')
        raw = base64.b64decode(part['bytes'], validate=True)
        if len(raw) != min(CHUNK, header['size'] - len(result)):
            raise ValueError('portrait chunk length')
        result.extend(raw)
    if not hmac.compare_digest(hashlib.sha256(result).hexdigest(), header['sha256']):
        raise ValueError('portrait digest')
    return bytes(result), header['metadata']
