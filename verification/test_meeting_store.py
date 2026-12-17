"""Synthetic portraits, actual SQLite transactions and the production pilot vault."""
import base64
from contextlib import closing
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

import meeting_store as store
import recovery
import sqlite_retention
import subject_access
import subject_erasure
from identity import IdentityVault
from test_enrollment_policy import NOW
from test_erasure_helpers import sqlite_restore
from test_subject_erasure import fixture_decision, fixture_ledger
from wallet import Wallet


IDENT = 'a' * 64
IMAGE = b'synthetic-chip-image-' * 2000
METADATA = {'source': 'synthetic-only-private', 'captured': '2025-03-19'}


class MeetingStoreTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.path = self.root/'wallet.sqlite'
        self.wallet = Wallet(self.path, 'https://example.invalid', crypto=lambda *a, **k: None)
        self.vault = self.wallet.vault
        key = self.vault.key(create=True)
        self.fingerprint = hashlib.sha256(key).hexdigest()
        with self.wallet.transaction() as db:
            self.assertFalse(store.exists(db, IDENT))
            store.remove(db, IDENT)
            self.assertIsNone(db.execute("SELECT 1 FROM sqlite_master WHERE name='meeting_portraits'").fetchone())
            store.install(db)
            for credential in (IDENT, 'b'*64):
                person = 'p'+credential
                sealed = self.vault.crypt('seal', credential, person, {'displayName': 'SYNTHETIC'})
                db.execute('INSERT INTO credentials VALUES(?,?,?,?,?,?,?)',
                    (credential, 'key-'+credential, 'ACTIVE', NOW-100, NOW+100, 'TEST_DECISION', 'sub-'+credential))
                db.execute('INSERT INTO persons VALUES(?,?)', (person, 'tag-'+credential))
                db.execute('INSERT INTO profile_documents VALUES(?,?)', (credential, 'tag-'+credential))
                db.execute('INSERT INTO profiles VALUES(?,?,?,?,?,?)',
                    (credential, person, 'version-'+credential, json.dumps(sealed), NOW, NOW+100))
            self.profile = db.execute('SELECT * FROM profiles WHERE credential=?', (IDENT,)).fetchone()
            store.store(db, self.vault, self.profile, IMAGE, METADATA)

    def test_exact_bytes_and_no_decryption_of_chunks_for_description(self):
        with self.wallet.transaction() as db:
            raw = db.execute('SELECT sealed FROM meeting_portraits').fetchone()[0]
            self.assertNotIn(METADATA['source'], raw)
            self.assertNotIn(base64.b64encode(IMAGE[:48]).decode(), raw)
            with patch.object(self.vault, 'crypt', wraps=self.vault.crypt) as crypt:
                self.assertEqual(METADATA, store.describe(db, self.vault, self.profile))
                self.assertEqual(1, crypt.call_count)
                self.assertEqual((IMAGE, METADATA), store.load(db, self.vault, self.profile))
                self.assertTrue(all(len(call.args[2]) <= 128 for call in crypt.call_args_list))
            with self.assertRaises(ValueError):
                store.store(db, self.vault, self.profile, b'new', {})
            self.assertTrue(store.exists(db, IDENT))
            store.remove(db, IDENT)
            self.assertFalse(store.exists(db, IDENT))
            with self.assertRaises(ValueError):
                store.load(db, self.vault, self.profile)

    def test_rejects_reordering_missing_chunks_and_splicing_between_records(self):
        with self.wallet.transaction() as db:
            def read():
                return json.loads(db.execute('SELECT sealed FROM meeting_portraits').fetchone()[0])
            first = read()
            store.remove(db, IDENT)
            store.store(db, self.vault, self.profile, IMAGE, METADATA)
            second = read()
            for chunks in (first['chunks'][::-1], first['chunks'][:-1], second['chunks'],
                           first['chunks'][:1]*2, first['chunks'] + first['chunks']):
                db.execute('UPDATE meeting_portraits SET sealed=?', (json.dumps(dict(first, chunks=chunks)),))
                with self.assertRaises(ValueError):
                    store.load(db, self.vault, self.profile)

    def test_tampered_header_and_wrong_key_cannot_supply_metadata(self):
        wrong = IdentityVault(self.root/'alternate.key', remote_socket='')
        wrong.key(create=True)
        with self.wallet.transaction() as db:
            with self.assertRaises(ValueError):
                store.describe(db, wrong, self.profile)
            raw = json.loads(db.execute('SELECT sealed FROM meeting_portraits').fetchone()[0])
            tag = base64.b64decode(raw['header']['tag'])
            raw['header']['tag'] = base64.b64encode(bytes([tag[0] ^ 1])+tag[1:]).decode()
            db.execute('UPDATE meeting_portraits SET sealed=?', (json.dumps(raw),))
            with self.assertRaises(ValueError):
                store.describe(db, self.vault, self.profile)

    def test_rejects_swapped_profile_person_and_version(self):
        with self.wallet.transaction() as db:
            other = db.execute('SELECT * FROM profiles WHERE credential=?', ('b'*64,)).fetchone()
            db.execute('INSERT INTO meeting_portraits SELECT ?,sealed FROM meeting_portraits', (other['credential'],))
            with self.assertRaises(ValueError):
                store.describe(db, self.vault, other)
            for field, value in (('version', 'new-version'), ('person', other['person'])):
                db.execute('UPDATE profiles SET '+field+'=? WHERE credential=?', (value, IDENT))
                current = db.execute('SELECT * FROM profiles WHERE credential=?', (IDENT,)).fetchone()
                with self.assertRaises(ValueError):
                    store.describe(db, self.vault, current)
                with self.assertRaises(ValueError):
                    store.describe(db, self.vault, self.profile)
                db.execute('UPDATE profiles SET '+field+'=? WHERE credential=?', (self.profile[field], IDENT))

    def test_bounds_and_transaction_rollback(self):
        with self.assertRaisesRegex(ValueError, 'size'):
            with self.wallet.transaction() as db:
                store.remove(db, IDENT)
                store.store(db, self.vault, self.profile, b'x'*(store.MAX_IMAGE+1), {})
        with self.wallet.transaction() as db:
            self.assertTrue(store.exists(db, IDENT))
            for image, metadata in ((b'', {}), (IMAGE, {'x': 'y'*16384})):
                with self.assertRaises(ValueError):
                    store.store(db, self.vault, self.profile, image, metadata)

    def test_case_reports_presence_only_and_erasure_covers_original(self):
        config = fixture_decision([IDENT])
        subject_access.export_case(self.path, self.root/'review', config['case'], 'f'*40)
        report = (self.root/'review'/'case.json').read_text()
        self.assertEqual([{'credential': IDENT}], json.loads(report)['records']['meeting_portraits'])
        self.assertNotIn(METADATA['source'], report)
        self.assertNotIn(base64.b64encode(IMAGE[:48]).decode(), report)
        with self.wallet.transaction() as db:
            db.execute("UPDATE credentials SET state='REVOKED' WHERE id=?", (IDENT,))
        plan = subject_erasure.sqlite_case(self.path, config, clock=lambda: NOW+1)
        self.assertEqual(1, plan['delete']['meeting_portraits'])
        subject_erasure.sqlite_case(self.path, config, apply=True, expected=plan['planSHA256'],
                                    ledger_value=fixture_ledger(config), clock=lambda: NOW+1)
        with self.wallet.transaction() as db:
            self.assertFalse(store.exists(db, IDENT))
            self.assertIsNone(db.execute('SELECT 1 FROM profiles WHERE credential=?', (IDENT,)).fetchone())

    def test_retention_cascades_and_backup_restore_never_resurrect(self):
        snapshot = recovery.backup(self.wallet, self.root/'copy')
        with closing(sqlite3.connect(snapshot)) as db:
            self.assertFalse(store.exists(db, IDENT))
        with self.wallet.transaction() as db:
            self.assertTrue(store.exists(db, IDENT))
        # Also simulate an older external backup taken before withdrawal.
        binding = self.root/'backup.binding'
        digest = recovery.bind_backup(self.path, self.vault.path, self.fingerprint, binding)
        target = sqlite_restore(self.path, self.root/'restore', self.vault.path, binding=binding, binding_sha256=digest)
        with closing(sqlite3.connect(target)) as db:
            self.assertFalse(store.exists(db, IDENT))
            self.assertEqual('REVOKED', db.execute('SELECT state FROM credentials WHERE id=?', (IDENT,)).fetchone()[0])
        sqlite_retention.maintain(self.path, {'version': 1, 'reference': 'TEST_POLICY_001',
            'profileDays': 1, 'authenticationRequestDays': 1}, apply=True, clock=lambda: NOW+200000)
        with self.wallet.transaction() as db:
            self.assertFalse(store.exists(db, IDENT))
            self.assertIsNone(db.execute('SELECT 1 FROM profiles WHERE credential=?', (IDENT,)).fetchone())
