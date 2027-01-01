"""Encrypted, time-limited review cases. No public image access or approval route."""
import base64
import hashlib
import json
import secrets
import sqlite3

WAITING = 'tjipp:review'
AUTO = 'tjipp:automatic'
APPROVED = 'tjipp:manual:'
TTL = 86400
CHUNK = 24000


def install(db):
    db.execute('''CREATE TABLE IF NOT EXISTS manual_reviews(
        credential TEXT PRIMARY KEY REFERENCES profiles(credential) ON DELETE CASCADE,
        deadline INTEGER NOT NULL, sealed TEXT NOT NULL CHECK(length(sealed)<=5000000))''')
    db.execute('CREATE INDEX IF NOT EXISTS review_deadline ON manual_reviews(deadline)')


def prepare(portrait, frames, order):
    from profile_worker import review_image
    if len(frames) != 3 or sorted(order) != ['front', 'left', 'right']:
        raise ValueError('review frames')
    # A sandboxed transcode strips metadata and bounds size. No face features are derived.
    return [(label, review_image(image)) for label, image in zip(['document', *order], [portrait, *frames])]


def choice(db, ident, receipt):
    from enrollment_policy import unique_object
    row = db.execute('''SELECT c.proof FROM enrollment_consents c JOIN credential_consents b
        ON b.receipt=c.id WHERE b.credential=? AND c.id=? AND c.subject=? AND c.withdrawn IS NULL''',
        (ident, receipt, ident)).fetchone()
    if row is None: raise ValueError('missing review choice')
    payload = json.loads(row[0], object_pairs_hook=unique_object)['payload']
    data = json.loads(base64.b64decode(payload, validate=True), object_pairs_hook=unique_object)
    value = data['acceptance']
    if value.get('manualReview') is True and value['biometricsAccepted'] is False: return 'manual'
    if 'manualReview' not in value and value['biometricsAccepted'] is True: return 'automatic'
    raise ValueError('ambiguous review choice')


def seal(vault, ident, version, images):
    if (len(images) != 4 or images[0][0] != 'document'
            or sorted(k for k, _ in images) != ['document','front','left','right']):
        raise ValueError('incomplete review')
    context = 'review-v1:' + version
    nonce = secrets.token_hex(16)
    parts, manifest = [], []
    for label, image in images:
        if not 0 < len(image) <= 500000: raise ValueError('review image size')
        manifest.append([label, len(image), hashlib.sha256(image).hexdigest()])
        for start in range(0, len(image), CHUNK):
            encoded = base64.b64encode(image[start:start+CHUNK]).decode()
            parts.append(vault.crypt('seal', ident, f'{context}:{nonce}:{len(parts)}', {'image': encoded}))
    header = vault.crypt('seal', ident, context, {'nonce':nonce,'manifest':manifest})
    return json.dumps([header, parts], separators=(',', ':'))


def unseal(vault, ident, version, sealed):
    if not 0 < len(sealed) <= 5000000: raise ValueError('review size')
    context = 'review-v1:' + version
    header, parts = json.loads(sealed)
    if not isinstance(parts, list) or not 4 <= len(parts) <= 4 * ((500000 + CHUNK - 1) // CHUNK):
        raise ValueError('review parts')
    metadata = vault.crypt('open', ident, context, header)
    nonce = metadata['nonce']
    images, index = {}, 0
    for label, size, digest in metadata['manifest']:
        if not 0 < size <= 500000 or label in images: raise ValueError('review format')
        image = bytearray()
        for start in range(0, size, CHUNK):
            if index >= len(parts): raise ValueError('incomplete review')
            part = vault.crypt('open', ident, f'{context}:{nonce}:{index}', parts[index])
            image.extend(base64.b64decode(part['image'], validate=True))
            index += 1
        if len(image) != size or hashlib.sha256(image).hexdigest() != digest: raise ValueError('review integrity')
        images[label] = bytes(image)
    if index != len(parts) or sorted(images) != ['document','front','left','right']:
        raise ValueError('review images')
    return images


def require_pending(db, ident, now):
    row = db.execute('''SELECT r.deadline,p.version,r.sealed FROM manual_reviews r
        JOIN profiles p ON p.credential=r.credential JOIN credentials c ON c.id=r.credential
        JOIN credential_consents b ON b.credential=c.id JOIN enrollment_consents e ON e.id=b.receipt
        WHERE c.id=? AND c.state='PENDING_REVIEW' AND c.decision=? AND e.withdrawn IS NULL
          AND r.deadline>? AND p.document_expires>?''', (ident, WAITING, now, now)).fetchone()
    if row is None: raise ValueError('review unavailable')
    return row


def expire(db, now):
    if not isinstance(db, sqlite3.Connection):
        return db.execute('SELECT expire_manual_reviews()').fetchone()[0]
    rows = db.execute('SELECT credential FROM manual_reviews WHERE deadline<=? LIMIT 100',(now,)).fetchall()
    for row in rows:
        import meeting_store
        meeting_store.remove(db, row[0])
        db.execute("UPDATE credentials SET state='REVOKED' WHERE id=? AND state='PENDING_REVIEW'",(row[0],))
        db.execute('DELETE FROM manual_reviews WHERE credential=?',(row[0],))
        db.execute("INSERT INTO events(credential,kind,time) VALUES(?,'REVOKED',?)",(row[0],now))
    return len(rows)
