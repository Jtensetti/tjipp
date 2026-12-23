"""Android enrollment over WSGI with a synthetic CA, real EC signatures, SQLite and synthetic inputs."""
import base64
from dataclasses import replace
import hashlib
import io
import json
from pathlib import Path
import secrets
import tempfile
import unittest
from unittest.mock import Mock, patch

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from android_enrollment import PACKAGE, PolicyFile, policy_from_bytes
from enrollment_policy import EnrollmentPolicy
from native import NativeSessions
from runtime import Runtime
from serve import load_config
from test_android_attestation import fixture
from test_chip_fixture import ChipFixture, fixture_order
from test_enrollment_consent import synthetic_document
from test_enrollment_policy import NOW, fixture_policy
from wallet import Wallet


def b64(data):
    return base64.b64encode(data).decode('ascii')


def spki(key):
    return b64(key.public_key().public_bytes(serialization.Encoding.DER,
                                           serialization.PublicFormat.SubjectPublicKeyInfo))


class Fixed:
    def __init__(self, policy, clock): self.policy, self.clock = policy, clock
    def current(self):
        if self.clock() >= self.policy.status_expires_at: raise ValueError('expired')
        return self.policy


def sign(key, message):
    return b64(key.sign(message, ec.ECDSA(hashes.SHA256())))


class AndroidEnrollmentTests(unittest.TestCase):
    def make_lab(self, origin, pairing):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.now = NOW
        self.wallet = Wallet(self.root/'wallet.sqlite', origin, clock=lambda: self.now)
        self.notice = EnrollmentPolicy(fixture_policy(), clock=lambda: self.now)
        self.passport = Mock(return_value=synthetic_document())
        self.biometry = Mock(return_value=([.9]*3, [.9]*3, [0, -.25, .25]))
        self.challenge = secrets.token_urlsafe(32)
        self.policy, self.chain, self.key = fixture(hashlib.sha256(self.challenge.encode()).digest(), NOW)
        self.apple = Mock()
        self.android = Fixed(self.policy, lambda: self.now)
        self.native = NativeSessions(self.apple, self.passport, None, None, wallet=self.wallet,
            enrollment_policy=self.notice, clock=lambda: self.now, wall_clock=lambda: self.now,
            chip_factory=ChipFixture, biometrics=self.biometry, pose_order=fixture_order, android=self.android)
        self.addCleanup(self.native.close)
        self.app = Runtime(self.native, self.wallet, self.wallet.origin, pairing, new_registrations_enabled=True)

    def setUp(self):
        self.make_lab('https://127.0.0.1:8765', 'a'*43)
        with patch('native.secrets.token_urlsafe', side_effect=[secrets.token_urlsafe(32), self.challenge]):
            start = self.post('/native/start', {})
        self.ident = start['id']
        self.registration = {'id': self.ident, 'platform': 'android', 'certificateChain': list(map(b64,self.chain)),
                             'devicePublicKey': spki(self.key), 'proof': sign(self.key, start['challenge'].encode())}

    def request(self, path, body, token='a'*43):
        raw = json.dumps(body).encode()
        return {'REQUEST_METHOD':'POST','PATH_INFO':path,'HTTP_HOST':'127.0.0.1:8765',
                'HTTP_ORIGIN':self.wallet.origin,'HTTP_X_CSRF_TOKEN':token,'wsgi.url_scheme':'https',
                'CONTENT_TYPE':'application/json','CONTENT_LENGTH':str(len(raw)),
                'REMOTE_ADDR':'127.0.0.1','wsgi.input':io.BytesIO(raw)}

    def post(self, path, body, expected=200, token='a'*43):
        status, response = self.app.dispatch(self.request(path, body, token))
        self.assertEqual(expected, status, path)
        return response

    def signed(self, data):
        raw = json.dumps(data).encode()
        return {'id': self.ident, 'payload': b64(raw), 'assertion': sign(self.key, raw)}

    def consent(self, **changes):
        notice = self.post('/native/notice', {})
        registered = self.post('/native/attest', self.registration)
        data = registered | {'devicePublicKey': spki(self.key), 'receipt': secrets.token_hex(32),
            'acceptance': {'policyDigest':notice['digest'],'termsAccepted':True,'biometricsAccepted':True}}
        request = self.signed(data | changes)
        return request | {'deviceProof': request['assertion']}

    def test_signed_enrollment_and_wallet_snapshot(self):
        accepted = self.post('/native/consent', self.consent())
        document = {'id':self.ident,'nonce':accepted['nonce'],'devicePublicKey':spki(self.key),
                    'sod':'YQ==','dg1':'YQ==','dg2':'YQ==','dg14':'YQ=='}
        chip = self.post('/native/chip/start', self.signed(document))
        capture = self.post('/native/chip/step', {'id': self.ident, 'chipToken': chip['chipToken'],
                                                 'sequence': chip['sequence'], 'response':'kAA='})
        self.assertEqual(fixture_order(),capture['poses'])
        frames = self.signed({'id':self.ident,'nonce':capture['nonce'],'frames':['YQ==','Yg==','Yw==']})
        with patch('profile_worker.thumbnail',return_value=b'synthetic thumbnail'):
            result = self.post('/native/finish',frames)
        self.assertTrue(result['androidKeyAttestation'] and result['checksPassed'])
        self.assertNotIn('appAttest',result)
        self.assertFalse(result['issuanceEnabled'])
        self.assertEqual('PENDING_REVIEW', result['credential']['state'])
        self.post('/native/finish',frames,400)
        challenge = self.post('/wallet/challenge', {'credentialId':result['credential']['id'],
                                                     'action':'snapshot','requestId':None})
        snapshot = self.post('/wallet/execute', {'challengeId':challenge['id'],
            'signature':sign(self.key,base64.b64decode(challenge['signingInput']))})
        self.assertEqual('PENDING_REVIEW',snapshot['state'])

    def test_android_card_uses_authenticated_photo_only_during_enrollment(self):
        card = synthetic_document()
        card.identity.update(documentType='SWEDISH_NATIONAL_ID', issuingState='SWE', nationality='SWE')
        self.passport.return_value = card
        ident = self.enroll()
        self.biometry.assert_called_once_with(card.portrait, [b'a', b'b', b'c'])
        snapshot = self.holder(ident, 'snapshot')
        self.assertEqual('PENDING_REVIEW', snapshot['state'])
        self.assertEqual('SWEDISH_NATIONAL_ID', snapshot['identity']['documentType'])
        self.assertNotIn('portraitJpeg', snapshot['identity'])

    def enroll(self):
        accepted = self.post('/native/consent', self.consent())
        document = {'id':self.ident,'nonce':accepted['nonce'],'devicePublicKey':spki(self.key),
                    'sod':'YQ==','dg1':'YQ==','dg2':'YQ==','dg14':'YQ=='}
        chip = self.post('/native/chip/start', self.signed(document))
        capture = self.post('/native/chip/step', {'id': self.ident, 'chipToken': chip['chipToken'],
                                                 'sequence': chip['sequence'], 'response':'kAA='})
        frames = self.signed({'id':self.ident,'nonce':capture['nonce'],'frames':['YQ==','Yg==','Yw==']})
        with patch('profile_worker.thumbnail',return_value=b'\xff\xd8synthetic\xff\xd9'):
            return self.post('/native/finish',frames)['credential']['id']

    def holder(self, credential, action, request=None, pin=None, new=None, expected=200):
        from wallet import execution_bytes
        challenge = self.post('/wallet/challenge', {'credentialId':credential,'action':action,'requestId':request})
        raw = base64.b64decode(challenge['signingInput'])
        envelope = json.loads(raw)
        body = {'challengeId':challenge['id']}
        if envelope['version'] == 2:
            body |= {'codeNonce':'ab'*32} | ({'pin':pin} if pin else {}) | ({'newPin':new} if new else {})
            raw = execution_bytes(raw, envelope, body)
        return self.post('/wallet/execute', body | {'signature':sign(self.key, raw)}, expected)

    def test_android_holder_logs_in_and_signs_with_security_code(self):
        credential = self.enroll()
        self.wallet.activate(credential, 'test-decision')
        login = self.wallet.start_request(credential)['id']
        signing = self.wallet.federation_start('test', 'https://sp.example.test', 'Jag godkänner avtalet.', 'pin')['id']
        self.assertEqual('ACTIVE', self.holder(credential, 'approve', login)['state'])
        self.assertTrue(self.holder(credential, 'set-pin', new='482916')['securityCode']['set'])
        inspected = self.holder(credential, 'inspect', signing)['requests'][0]
        self.assertEqual(('pin', 'Jag godkänner avtalet.'), (inspected['verification'], inspected['signMessage']))
        refused = self.holder(credential, 'sign', signing, pin='135790', expected=403)
        self.assertEqual({'error':'PIN_INCORRECT','attemptsRemaining':4}, refused)
        # The app retries straight away with the request it is showing.
        self.assertEqual('ACTIVE', self.holder(credential, 'sign', signing, pin='482916')['state'])

    def test_no_public_admission_and_no_android_without_policy(self):
        self.post('/native/attest',self.registration,403,token='')
        apple = NativeSessions(Mock(),None,None,None)
        self.addCleanup(apple.close)
        with self.assertRaises(ValueError):
            apple.register(self.registration | {'id':apple.start()['id']})
        apple.attest.check.assert_not_called()
        with self.assertRaises(ValueError):
            NativeSessions(Mock(),None,None,None,wallet=self.wallet,android=self.android)

    def test_android_session_cannot_continue_as_apple(self):
        self.post('/native/attest',self.registration)
        self.post('/native/consent',{'id':self.ident,'payload':'e30=','assertion':'x','deviceProof':'x'},400)
        self.apple.check.assert_not_called()

    def test_key_substitution_even_with_a_signed_choice(self):
        other = ec.generate_private_key(ec.SECP256R1())
        request = self.consent(devicePublicKey=spki(other))
        request['deviceProof'] = sign(other, base64.b64decode(request['payload']))
        self.post('/native/consent',request,400)
        self.passport.assert_not_called()

    def test_fresh_challenge_is_required(self):
        new = self.post('/native/start',{})
        self.post('/native/attest',self.registration | {'id':new['id'],
                  'proof':sign(self.key,new['challenge'].encode())},400)

    def test_android_attestation_requires_the_reported_spki(self):
        other = ec.generate_private_key(ec.SECP256R1())
        self.post('/native/attest', self.registration | {'devicePublicKey':spki(other)}, 400)
        self.post('/native/attest', self.registration, 400)

    def test_withdrawal_blocks_chip_access(self):
        consent = self.post('/native/consent', self.consent())
        payload = json.dumps({'action':'withdraw-enrollment-consent', 'origin':self.wallet.origin,
                              'receipt':consent['receipt']}).encode()
        response = self.post('/native/withdraw', {'publicKey':spki(self.key),
                              'payload':b64(payload),'signature':sign(self.key,payload)})
        self.assertTrue(response['withdrawn'])
        document = {'id':self.ident,'nonce':consent['nonce'],'devicePublicKey':spki(self.key),
                    'sod':'YQ==','dg1':'YQ==','dg2':'YQ==','dg14':'YQ=='}
        self.post('/native/chip/start', self.signed(document), 400)
        self.passport.assert_not_called()

    def test_replayed_consent_cannot_enter_document_phase(self):
        choice = self.consent()
        self.post('/native/consent', choice)
        self.post('/native/chip/start', {k:v for k,v in choice.items() if k != 'deviceProof'}, 400)
        self.passport.assert_not_called()
        self.assertNotIn(self.ident,self.native.pending)

    def test_invalid_key_proof_burns_challenge(self):
        self.post('/native/attest',self.registration | {'proof':sign(self.key,b'other')},400)
        self.post('/native/attest',self.registration,400)

    def test_invalid_assertion_is_not_replaced_by_valid_device_proof(self):
        request = self.consent()
        self.post('/native/consent',request | {'assertion':sign(self.key,b'other')},400)
        self.post('/native/consent',request,400)
        self.passport.assert_not_called()

    def test_status_expiry_stops_pending_consent(self):
        self.android.policy = replace(self.policy,status_expires_at=NOW+20)
        request = self.consent()
        self.now += 20
        self.post('/native/consent',request,400)

    def test_configuration_requires_the_strict_path(self):
        config = dict(bind='127.0.0.1',origin=self.wallet.origin,tlsCert='/missing',tlsKey='/missing',
                      csca='/missing',cscaCrl='/missing',database='/private/wallet.sqlite',pairingFile='/missing',
                      team='ABCDE12345',bundle='se.folkidentitet.tjipp',developmentAttestation=False,
                      enrollmentPolicyFile='/private/policy.json',androidPolicyFile='/private/android.json')
        path = self.root/'config.json'
        for change in (dict(publicEnrollment=True),dict(poseCheck='log'),dict(cscaCrl=None),
                       dict(enrollmentPolicyFile=None),dict(androidPolicyFile='relative.json')):
            path.write_text(json.dumps({k:v for k,v in (config | change).items() if v is not None}))
            with self.assertRaisesRegex(ValueError,'Android requires'):
                load_config(path)

    def test_policy_file_reloads_and_must_be_private(self):
        value = {'roots':list(map(b64,self.policy.roots)), 'signingSha256':self.policy.signing_sha256.hex(),
                 'statusExpiresAt':NOW+100,'revokedSerials':[], 'minVersion':1}
        path = self.root/'android.json'
        path.write_text(json.dumps(value)); path.chmod(0o600)
        source = PolicyFile(path, clock=lambda: self.now)
        self.assertEqual(NOW+100, source.current().status_expires_at)
        self.now += 100
        with self.assertRaises(ValueError): source.current()
        path.write_text(json.dumps(value | {'statusExpiresAt': self.now+3600, 'minVersion': 2}))
        self.assertEqual(2, source.current().min_version)
        path.chmod(0o644)
        with self.assertRaises(ValueError): source.current()

    def test_policy_snapshot(self):
        value = {'roots':list(map(b64,self.policy.roots)), 'signingSha256':self.policy.signing_sha256.hex(),
                 'statusExpiresAt':self.policy.status_expires_at,'revokedSerials':[], 'minVersion':1}
        self.assertEqual(self.policy,policy_from_bytes(json.dumps(value),now=NOW))
        self.assertEqual('se.folkidentitet.tjipp', PACKAGE)
        for change in (dict(roots=[]),dict(signingSha256='bad'),dict(minVersion=True),dict(statusExpiresAt=NOW),
                       dict(statusExpiresAt=NOW+86401),dict(revokedSerials=['junk']),dict(package='other')):
            with self.assertRaises(ValueError):
                policy_from_bytes(json.dumps(value | change),now=NOW)


class AndroidStatusTests(unittest.TestCase):
    def test_refresh_keeps_operator_fields_and_lists_every_status(self):
        import android_status
        policy, _, _ = fixture(b'c'*32, NOW)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/'android.json'
            path.write_text(json.dumps({'roots': list(map(b64, policy.roots)), 'signingSha256': 'ab'*32,
                'minVersion': 3, 'revokedSerials': [], 'statusExpiresAt': NOW+10}))
            status = json.dumps({'entries': {'00C0FFEE': {'status': 'REVOKED'}, 'a1': {'status': 'SUSPENDED'}}})
            android_status.refresh(path, status, NOW)
            value = json.loads(path.read_text())
            self.assertEqual(['a1', 'c0ffee'], value['revokedSerials'])
            self.assertEqual((3, NOW+86400, 0o600), (value['minVersion'], value['statusExpiresAt'], path.stat().st_mode & 0o777))
            for bad in ({'entries': {'xyz': {'status': 'REVOKED'}}}, {'entries': {'a': {'status': 'OK'}}}, {}):
                with self.assertRaises(ValueError):
                    android_status.refresh(path, json.dumps(bad), NOW)
            self.assertEqual(['a1', 'c0ffee'], json.loads(path.read_text())['revokedSerials'])

    def test_init_from_operator_roots(self):
        import android_status
        from cryptography.hazmat.primitives.serialization import Encoding
        from cryptography import x509
        policy, _, _ = fixture(b'c'*32, NOW)
        pem = b''.join(x509.load_der_x509_certificate(r).public_bytes(Encoding.PEM) for r in policy.roots)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/'android.json'
            start = android_status.initial(pem, 'AB:'*31 + 'AB', 2)
            android_status.refresh(path, json.dumps({'entries': {}}), NOW, start)
            loaded = policy_from_bytes(path.read_bytes(), now=NOW)
            self.assertEqual((policy.roots, bytes.fromhex('ab'*32), 2), (loaded.roots, loaded.signing_sha256, loaded.min_version))
            with self.assertRaises(ValueError): android_status.initial(pem, 'xyz', 1)
