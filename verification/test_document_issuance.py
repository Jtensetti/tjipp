"""Real SQLite, receipt signatures, profile encryption and lifecycle. Synthetic photo/chip/attestation inputs."""
from datetime import datetime, timezone
from unittest.mock import patch
import unittest
from dataclasses import replace
import test_enrollment_consent as lab
import test_android_enrollment as android
from test_chip_fixture import signed
from native import NativeSessions, AppAttest
from serve import validate_issuance
import manual_review


class IssuanceTests(unittest.TestCase):
    setUpClass = classmethod(lab.EnrollmentConsentTests.setUpClass.__func__)
    registered = lab.EnrollmentConsentTests.registered
    choice = lab.EnrollmentConsentTests.choice
    consent_request = lab.EnrollmentConsentTests.consent_request
    document = lab.EnrollmentConsentTests.document
    complete_capture = lab.EnrollmentConsentTests.complete_capture
    withdrawal = lab.EnrollmentConsentTests.withdrawal

    def setUp(self):
        lab.EnrollmentConsentTests.setUp(self)
        self.native.document_issuance = True
        self.passport.return_value = lab.synthetic_document()
        for func in ['thumbnail','review_image']:
            transform = patch('profile_worker.'+func,side_effect=lambda x: b'jpeg-'+x)
            transform.start()
            self.addCleanup(transform.stop)

    def enroll(self,manual=False):
        reg = self.registered()
        data = self.choice(reg)
        if manual: data['acceptance'].update(manualReview=True,biometricsAccepted=False)
        self.receipt=data['receipt']
        consent = self.native.consent(self.consent_request(reg['id'], data))
        self.frames = self.complete_capture(consent)
        return self.native.finish(self.frames)

    def status(self, ident):
        with self.wallet.transaction() as db: return self.wallet.snapshot(db, ident)

    def test_auto_works_until_day_after_expiry_in_stockholm(self):
        result = self.enroll()
        self.assertTrue(result['issuanceEnabled'])
        ident = result['credential']['id']
        end = int(datetime(2040,1,1,23,tzinfo=timezone.utc).timestamp())
        self.assertEqual({'id':ident,'state':'ACTIVE','expiresAt':end},result['credential'])
        with self.assertRaises(ValueError): self.native.finish(self.frames)
        self.now=end-1
        status=self.status(ident)
        self.assertEqual(('PRODUCTION',True,'ACTIVE'),(status['environment'],status['tjippIssued'],status['state']))
        self.now=end
        self.assertEqual('EXPIRED',self.status(ident)['state'])
        with self.assertRaises(ValueError): self.wallet.start_request(ident)

    def test_card_summer_and_revocation(self):
        self.passport.return_value.identity.update(documentType='SWEDISH_NATIONAL_ID',issuingState='SWE',
            nationality='SWE',documentExpires='2040-07-14')
        result = self.enroll()['credential']
        self.assertEqual(datetime(2040,7,14,22,tzinfo=timezone.utc).timestamp(), result['expiresAt'])
        self.assertNotIn('portraitJpeg',self.status(result['id'])['identity'])
        self.wallet.revoke(result['id'])
        self.assertEqual('REVOKED',self.status(result['id'])['state'])
        with self.assertRaises(ValueError): self.wallet.activate(result['id'],'REVIEW-12345')

    def test_negative_result_never_falls_back_to_reviewer(self):
        for scores in [([.49]*3,[.9]*3,[0,-.25,.25]),([.9]*3,[.79]*3,[0,-.25,.25]),([.9]*3,[.9]*3,[0,0,0])]:
            self.biometry.return_value = scores
            result=self.enroll()
            self.assertFalse(result['checksPassed'] or result['issuanceEnabled'])
            self.assertIsNone(result['credential'])
        with self.wallet.transaction() as db:
            self.assertEqual(0,db.execute('SELECT count(*) FROM credentials').fetchone()[0])

    def test_manual_choice_requires_all_images_without_model_or_biometric_reservation(self):
        self.assertTrue(self.native.notice({})['manualReviewAvailable'])
        with patch.object(self.wallet,'biometric_attempt',side_effect=AssertionError), patch('native.check_poses',side_effect=AssertionError):
            result=self.enroll(manual=True)
        self.biometry.assert_not_called()
        self.assertEqual('NOT_PERFORMED',result['poseCheck'])
        ident=result['credential']['id']
        self.assertEqual('PENDING_REVIEW',self.status(ident)['state'])
        self.assertFalse(self.status(ident)['tjippIssued'])
        with self.assertRaises(ValueError): self.wallet.start_request(ident)
        with self.assertRaises(ValueError): self.wallet.activate(ident,'REFERENCE-123')
        with self.assertRaises(ValueError): self.wallet.decide_review(ident,'REFERENCE-123',approve=True)
        with self.wallet.transaction() as db:
            self.assertNotIn('synthetic portrait',db.execute('SELECT sealed FROM manual_reviews').fetchone()[0])
        self.assertEqual({'document':b'jpeg-synthetic portrait','front':b'jpeg-a','right':b'jpeg-b','left':b'jpeg-c'},
                         self.wallet.review(ident))
        self.wallet.decide_review(ident,'REFERENCE-123',approve=True)
        self.now+=4*86400
        self.assertEqual('ACTIVE',self.status(ident)['state'])
        self.assertTrue(self.status(ident)['tjippIssued'])
        self.assert_empty()
        with self.assertRaises(ValueError): self.wallet.decide_review(ident,'REFERENCE-123',approve=True)

    def test_multipart_review_pictures_keep_their_order_and_are_bound_to_the_case(self):
        import json
        ident = self.enroll(True)['credential']['id']
        with self.wallet.transaction() as db:
            version = manual_review.require_pending(db,ident,self.now)['version']
        images = [(label, label.encode() * 11000) for label in ('document','right','front','left')]
        vault = self.wallet.vault
        sealed = manual_review.seal(vault,ident,version,images)
        self.assertEqual(dict(images), manual_review.unseal(vault,ident,version,sealed))
        header, parts = json.loads(sealed)
        self.assertGreater(len(parts),len(images))
        for bad in (parts[:-1], list(reversed(parts)), parts + [parts[0]]):
            with self.assertRaises(ValueError):
                manual_review.unseal(vault,ident,version,json.dumps([header,bad]))
        with self.assertRaises(ValueError):
            manual_review.unseal(vault,ident,'0'*64,sealed)

    def test_operator_can_close_without_deciding_then_approve(self):
        import review_cli
        ident = self.enroll(True)['credential']['id']
        with patch('review_cli.display', return_value=None) as viewer:
            review_cli.local(self.wallet, 'review', ident)
            self.assertEqual({'document','front','left','right'}, set(viewer.call_args.args[0]))
        self.assertEqual('PENDING_REVIEW', self.status(ident)['state'])
        with patch('review_cli.display', return_value=True), patch('builtins.print'):
            review_cli.local(self.wallet, 'review', ident)
        self.assertEqual('ACTIVE', self.status(ident)['state'])
        self.assert_empty()

    def test_stale_review_on_refresh(self):
        ident = self.enroll(True)['credential']['id']
        self.now += 86400
        self.assertEqual('REVOKED', self.status(ident)['state'])
        self.assert_empty()

    def assert_empty(self):
        with self.wallet.transaction() as db:
            self.assertEqual(0,db.execute('SELECT count(*) FROM manual_reviews').fetchone()[0])

    def test_backup_skips_private_review_queue(self):
        from recovery import backup
        from contextlib import closing
        import sqlite3
        ident=self.enroll(True)['credential']['id']
        snapshot=backup(self.wallet,self.root/'snapshot')
        with closing(sqlite3.connect(snapshot)) as db:
            self.assertEqual(0,db.execute('SELECT count(*) FROM manual_reviews').fetchone()[0])
        self.assertEqual(4,len(self.wallet.review(ident)))
        self.wallet.revoke(ident)
        self.assert_empty()

    def test_idle_maintenance_expires_without_any_holder_action(self):
        ident = self.enroll(True)['credential']['id']
        self.now += 86400
        self.native.expire_reviews()
        self.assert_empty()
        self.assertEqual('REVOKED', self.status(ident)['state'])

    def test_expired_review(self):
        ident=self.enroll(True)['credential']['id']
        self.now+=86400
        with self.assertRaises(ValueError): self.wallet.review(ident)
        with self.wallet.transaction() as db: self.assertEqual(1,manual_review.expire(db,self.now))
        self.assert_empty()
        self.assertEqual('REVOKED',self.status(ident)['state'])

    def test_withdrawal_block_and_delete(self):
        ident=self.enroll(True)['credential']['id']
        self.wallet.review(ident)
        self.wallet.withdraw_acceptance(self.withdrawal(self.receipt))
        self.assert_empty()
        self.assertEqual('REVOKED',self.status(ident)['state'])
        with self.assertRaises(ValueError): self.wallet.decide_review(ident,'REFERENCE-123',approve=True)

    def test_negative_review(self):
        ident=self.enroll(True)['credential']['id']
        self.wallet.review(ident)
        self.wallet.decide_review(ident,'REFERENCE-123',approve=False)
        self.assert_empty()
        self.assertEqual('REVOKED',self.status(ident)['state'])

    def test_legacy_and_conflicting_choices_refused(self):
        for manual,accepted,enabled in [(True,True,True),(False,False,True),(True,False,False)]:
            self.native.document_issuance = enabled
            reg=self.registered()
            data=self.choice(reg)
            data['acceptance'].update(manualReview=manual,biometricsAccepted=accepted)
            with self.assertRaises(ValueError): self.native.consent(self.consent_request(reg['id'], data))

    def test_no_production_calibration_or_development_attestation(self):
        valid=dict(documentIssuance=True,origin='https://api.folkidentitet.se',developmentAttestation=False,
                   cscaCrl='/crl',enrollmentPolicyFile='/notice')
        validate_issuance(valid)
        for change in [dict(origin='https://test.invalid'), dict(poseCheck='log'), dict(cscaCrl=None),
                       dict(developmentAttestation=True), dict(documentIssuance=1)]:
            with self.assertRaises(ValueError): validate_issuance(valid|change)
        with self.assertRaises(ValueError):
            NativeSessions(AppAttest('A'*10,'example',True),self.passport,None,None,wallet=self.wallet,
                chip_factory=lab.ChipFixture,enrollment_policy=self.policy,biometrics=self.biometry,document_issuance=True)


class AndroidIssuance(unittest.TestCase):
    def test_attestation_and_immediate_activation(self):
        fixture=android.AndroidEnrollmentTests()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        fixture.native.document_issuance=True
        ident=fixture.enroll()
        self.assertEqual('ACTIVE',fixture.holder(ident,'snapshot')['state'])
        self.assertEqual('REVOKED',fixture.holder(ident,'revoke')['state'])

    def test_android_human_route_never_calls_models(self):
        fixture=android.AndroidEnrollmentTests()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        fixture.native.document_issuance=True
        notice = fixture.post('/native/notice', {})
        consent = fixture.consent(acceptance={'policyDigest':notice['digest'], 'termsAccepted':True,
                                              'biometricsAccepted':False, 'manualReview':True})
        with patch.object(fixture,'consent',return_value=consent), patch('profile_worker.review_image',side_effect=lambda x: x):
            ident=fixture.enroll()
        fixture.biometry.assert_not_called()
        self.assertEqual('PENDING_REVIEW',fixture.holder(ident,'snapshot')['state'])
        self.assertEqual(4,len(fixture.wallet.review(ident)))
        fixture.wallet.decide_review(ident,'REFERENCE-123',approve=True)
        self.assertEqual('ACTIVE',fixture.holder(ident,'snapshot')['state'])

    def test_play_and_direct_certificate_are_independent(self):
        from android_attestation import verify_attestation
        import hashlib
        h=hashlib.sha256(b'fixture').digest()
        policy,chain,key=android.fixture(h,android.NOW)
        play=replace(policy, signing_sha256=b'X'*32,play_signing_sha256=policy.signing_sha256)
        self.assertTrue(verify_attestation(chain,h,play,now=android.NOW))
        with self.assertRaises(ValueError):
            verify_attestation(chain,h,replace(play,play_signing_sha256=b'Y'*32),now=android.NOW)
