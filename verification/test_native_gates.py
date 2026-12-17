"""NativeSessions: tröskelvärden för ansikte och liveness, samt engångsanvändning."""
import json
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import Mock, patch

from identity import VerifiedDocument
from native import NativeSessions
from test_passport_revocation import synthetic_evidence
from test_chip_fixture import ChipFixture, capture_ready, fixture_order, pose_matcher, signed
from test_wallet import crypt
from wallet import Wallet


class NativeGateTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(); self.addCleanup(tmp.cleanup)
        self.time = int(time.time())
        self.key = json.loads(crypt(op='new'))
        self.wallet = Wallet(Path(tmp.name)/'wallet.sqlite', 'https://api.openid.tensetti.io', clock=lambda: self.time)
        self.document = VerifiedDocument(b'synthetic portrait', dict(givenNames='ALICE', familyName='SYNTHETIC',
            birthDateMrz='900101', nationality='UTO', issuingState='UTO', documentNumber='TEST00001',
            documentExpires='2030-01-01'), revocation='CHECKED_CRL', revocation_valid_until=self.time+86400,
            evidence=synthetic_evidence())
        with self.wallet.transaction() as db:
            db.execute('UPDATE passport_issuance SET enabled=1 WHERE id=1')
        p = patch.object(VerifiedDocument, 'profile', return_value={'displayName': 'ALICE SYNTHETIC',
            'birthDateMrz': '900101', 'portraitJpeg': 'c3ludGhldGlj'})
        p.start(); self.addCleanup(p.stop)

    def test_thresholds_and_replay(self):
        attest = Mock()
        attest.check.side_effect = lambda op, **kw: {'publicKey': 'test'} if op == 'attestation' else {'signCount': kw['signCount']+1}
        matcher = pose_matcher(Mock()); pad = Mock()
        native = NativeSessions(attest, lambda _: self.document, matcher, pad, wallet=self.wallet,
            chip_factory=ChipFixture, pose_order=fixture_order, wall_clock=lambda: self.time)
        self.addCleanup(native.close)

        def request():
            start = native.start()
            registered = native.register({'id': start['id'], 'keyId': 'key', 'attestation': 'test'})
            payload = capture_ready(native, registered, dict(sod='YQ==', dg1='YQ==', dg2='YQ==', dg14='YQ==',
                devicePublicKey=self.key['publicKey']))
            return signed(start['id'], payload)

        for face, liveness in ((.49, .95), (.95, .79)):
            matcher.compare.return_value = face; pad.score.return_value = liveness
            self.assertIsNone(native.finish(request())['credential'])
        matcher.compare.return_value = .95; pad.score.return_value = .95
        r = request(); result = native.finish(r)
        self.assertEqual('PENDING_REVIEW', result['credential']['state'])
        self.assertFalse(result['issuanceEnabled'])
        self.assertNotIn('testBetaEndsAt', result)
        with self.assertRaises(ValueError): native.finish(r)


if __name__ == '__main__': unittest.main()
