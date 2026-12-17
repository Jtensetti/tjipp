"""Private WSGI lab with synthetic CA, real EC signatures, SQLite and synthetic inputs."""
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

from android_lab import AndroidLabSessions, policy_from_bytes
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


def sign(key, message):
    return b64(key.sign(message, ec.ECDSA(hashes.SHA256())))


class AndroidLabTests(unittest.TestCase):
    def make_lab(self, origin, pairing):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.now = NOW
        self.wallet = Wallet(self.root/'android-lab.sqlite', origin, clock=lambda: self.now)
        self.notice = EnrollmentPolicy(fixture_policy(), clock=lambda: self.now)
        self.passport = Mock(return_value=synthetic_document())
        self.biometry = Mock(return_value=([.9]*3, [.9]*3, [0, -.25, .25]))
        self.challenge = secrets.token_urlsafe(32)
        self.policy, self.chain, self.key = fixture(hashlib.sha256(self.challenge.encode()).digest(), NOW)
        self.native = AndroidLabSessions(self.policy, self.passport, None, None, wallet=self.wallet,
            enrollment_policy=self.notice, clock=lambda: self.now, wall_clock=lambda: self.now,
            chip_factory=ChipFixture, biometrics=self.biometry, pose_order=fixture_order)
        self.addCleanup(self.native.close)
        self.app = Runtime(self.native, self.wallet, self.wallet.origin, pairing, new_registrations_enabled=True)

    def setUp(self):
        self.make_lab('https://127.0.0.1:8765', 'a'*43)
        with patch('native.secrets.token_urlsafe', side_effect=[secrets.token_urlsafe(32), self.challenge]):
            start = self.post('/native/start', {})
        self.ident = start['id']
        self.registration = {'id': self.ident, 'platform': 'android', 'certificateChain': list(map(b64,self.chain)),
                             'devicePublicKey': spki(self.key), 'proof': sign(self.key, start['challenge'].encode())}

    def post(self, path, body, expected=200, token='a'*43):
        raw = json.dumps(body).encode()
        env = {'REQUEST_METHOD':'POST','PATH_INFO':path,'HTTP_HOST':'127.0.0.1:8765',
               'HTTP_ORIGIN':self.wallet.origin,'HTTP_X_CSRF_TOKEN':token,'wsgi.url_scheme':'https',
               'CONTENT_TYPE':'application/json','CONTENT_LENGTH':str(len(raw)),
               'REMOTE_ADDR':'127.0.0.1','wsgi.input':io.BytesIO(raw)}
        status, response = self.app.dispatch(env)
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

    def test_no_platform_fallback_or_public_admission(self):
        self.post('/native/attest',self.registration,403,token='')
        self.post('/native/attest',dict(id=self.ident, keyId='ios',attestation='ios'),400)
        self.post('/native/attest',self.registration,400)
        apple = NativeSessions(Mock(),None,None,None)
        self.addCleanup(apple.close)
        with self.assertRaises(ValueError):
            apple.register(self.registration | {'id':apple.start()['id']})
        apple.attest.check.assert_not_called()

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
        self.native.android_policy = replace(self.policy,status_expires_at=NOW+20)
        request = self.consent()
        self.now += 20
        self.post('/native/consent',request,400)

    def test_configuration_rejects_mixed_modes(self):
        config = dict(bind='127.0.0.1',origin=self.wallet.origin,tlsCert='/missing',tlsKey='/missing',
                      csca='/missing',cscaCrl='/missing',database='/private/android-lab.sqlite',pairingFile='/missing')
        path = self.root/'config.json'
        path.write_text(json.dumps(config))
        with self.assertRaisesRegex(ValueError,'do not match'):
            load_config(path)
        for change in (dict(publicEnrollment=True),dict(poseCheck='log'),dict(database='/private/wallet.sqlite'),
                       dict(trustedProxy='127.0.0.1'),dict(origin='https://api.openid.tensetti.io:8765')):
            path.write_text(json.dumps(config | change))
            with self.assertRaisesRegex(ValueError,'Private Android lab'):
                load_config(path,android_lab=True)

    def test_policy_snapshot(self):
        value = {'roots':list(map(b64,self.policy.roots)), 'signingSha256':self.policy.signing_sha256.hex(),
                 'statusExpiresAt':self.policy.status_expires_at,'revokedSerials':[], 'minVersion':1}
        self.assertEqual(self.policy,policy_from_bytes(json.dumps(value),now=NOW))
        for change in (dict(roots=[]),dict(signingSha256='bad'),dict(minVersion=True),dict(statusExpiresAt=NOW),
                       dict(statusExpiresAt=NOW+86401),dict(revokedSerials=['junk']),dict(package='other')):
            with self.assertRaises(ValueError):
                policy_from_bytes(json.dumps(value | change),now=NOW)
