"""Synthetic documents and evidence provider. Real device, authority and issuer signatures."""
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import redirect_stdout
from dataclasses import replace
from datetime import datetime, timezone
import io
import json
from pathlib import Path
import secrets
import subprocess
import tempfile
import unittest
from unittest.mock import patch, Mock

from meeting import Meetings, check_age, encode, crypto, PURPOSE
import meeting_store
from native import NativeSessions
from runtime import Runtime
from test_chip_fixture import ChipFixture, capture_ready, fixture_order, signed
from test_enrollment_consent import synthetic_document
from test_wallet import crypt
from wallet import Wallet


def keys():
    return json.loads(subprocess.check_output(['node','-e', """
        const {privateKey, publicKey} = require('node:crypto').generateKeyPairSync('ed25519');
        console.log(JSON.stringify({private:privateKey.export({format:'der',type:'pkcs8'}).toString('base64'),
                                   public:publicKey.export({format:'der',type:'spki'}).toString('base64')}));
    """]))


def epoch(value):
    return int(datetime.fromisoformat(value).replace(tzinfo=timezone.utc).timestamp())


class MeetingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.issuer, cls.authority = keys(), keys()
        cls.device = json.loads(crypt(op='new'))
        cls.second = json.loads(crypt(op='new'))

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.now = epoch('2026-12-15T23:59:30')
        self.wallet = Wallet(Path(temp.name)/'test.sqlite', 'https://localhost:8765', clock=lambda:self.now)
        self.secret = secrets.token_urlsafe(32)
        self.pairing = secrets.token_urlsafe(32)
        self.config = {'signer':self.issuer['private'], 'anchor':self.authority['public'],
            'evidenceSocket':'/synthetic/socket', 'readers':[
                {'audience':'desk-1','name':'Testkontor 1','secret':self.secret},
                {'audience':'desk-2','name':'Testkontor 2','secret':secrets.token_urlsafe(32)}]}
        self.wallet.meetings = self.service = Meetings(self.wallet, self.config, self.pairing)
        self.app = Runtime(None,self.wallet,self.wallet.origin,self.pairing)
        # Markers stand in for the already decoded chip image and a distinct thumbnail.
        self.doc = replace(synthetic_document(), portrait=b'\xff\xd8\xff'+b'synthetic-original'*3400+b'\xff\xd9')
        self.thumb = b'\xff\xd8\xffsynthetic-thumb\xff\xd9'
        self.enterContext(patch('profile_worker.thumbnail', return_value=self.thumb))
        self.override = {}
        self.issued = {}
        self.provider = self.enterContext(patch('meeting.ipc_request', side_effect=self.proof))
        self.nonce = secrets.token_hex(32)

    def proof(self, socket, query):
        self.assertEqual(socket, '/synthetic/socket')
        fields = dict(query, level=3, validUntil=self.now+3600)
        if query['type'] == 'tjipp-photo-proof-v1':
            fields.update(photoDate='2025-01-19', identifiedAt=self.now, reference='0'*64)
            fields.update(self.override)
        else:
            self.assertEqual(query['type'], 'tjipp-credential-proof-v1')
            fields.update(self.issued)
        raw = encode(fields)
        return {'payload':raw,'signature':crypto('sign',signer=self.authority['private'],payload=raw)}

    def enroll(self, opt=True):
        self.ident = self.wallet.enroll(self.device['publicKey'],self.doc,
                                       meeting_read_at=self.now if opt else None)['id']
        self.wallet.activate(self.ident, 'SYNTHETIC_01')

    def challenge(self, action, key=None):
        return self.wallet.challenge({'credentialId':self.ident,'action':action,'requestId':key})

    def sign(self, challenge, device=None):
        return {'challengeId':challenge['id'], 'signature':crypt(op='sign',
            key=(device or self.device)['privateKey'], payload=challenge['signingInput'])}

    def execute(self, action, key=None):
        return self.wallet.execute(self.sign(self.challenge(action,key)))

    def reader(self, route='collect', **edits):
        return self.service.reader('/meeting/'+route, 'desk-1', dict(id=self.key, nonce=self.nonce) | edits)

    def claim(self):
        self.key = self.execute('meeting-open')['meeting']['id']
        self.claimed = self.reader('claim')

    def approved(self):
        self.enroll()
        self.claim()
        snap = self.execute('meeting-share', self.key)
        self.assertEqual(snap['events'][0]['kind'], 'MEETING_APPROVED')
        self.assertNotIn('meeting',snap)

    def test_native_choice_bound_to_single_chip_session_after_attest_and_face_checks(self):
        attest = Mock()
        attest.check.side_effect = lambda op, **kw: {'publicKey':'key'} if op == 'attestation' else {'signCount':kw['signCount']+1}
        bio = Mock(return_value=([.9]*3,[.9]*3,[0,-.25,.25]))
        native = NativeSessions(attest,lambda _:self.doc,None,None,wall_clock=lambda:self.now,
            wallet=self.wallet,chip_factory=ChipFixture,biometrics=bio,pose_order=fixture_order)
        self.addCleanup(native.close)
        def finish(**values):
            start = native.start()
            ready = native.register(dict(id=start['id'],keyId='test',attestation='test'))
            frame = capture_ready(native,ready,dict(sod='YQ==',dg1='YQ==',dg2='YQ==',dg14='YQ==',
                                                 devicePublicKey=self.device['publicKey'], **values))
            return native.finish(signed(ready['id'],frame))
        for values in ({'meetingPortrait':1},{'meetingPortrait':True,'photoDate':'2026-01-01'},{'level':3}):
            with self.assertRaises(ValueError): finish(**values)
        bio.return_value = ([.9]*3,[.2]*3,[0,-.25,.25])
        self.assertIsNone(finish(meetingPortrait=True)['credential'])
        self.provider.assert_not_called()
        bio.return_value = ([.9]*3,[.9]*3,[0,-.25,.25])
        self.ident = finish(meetingPortrait=True)['credential']['id']
        self.assertTrue(self.execute('snapshot')['hasMeetingPortrait'])
        with self.assertRaises(ValueError): self.challenge('meeting-open')
        self.wallet.activate(self.ident,'SYNTHETIC_01')
        self.claim()

    def test_full_signed_round_trip_to_node_reader_and_minimal_disclosure(self):
        self.enroll()
        opened = self.execute('meeting-open')
        self.key = opened['meeting']['id']
        self.assertEqual(set(opened['meeting']), {'id','expiresAt'})
        self.assertEqual(opened['meeting']['expiresAt'],self.now+90)
        self.assertNotIn(base64.b64encode(self.doc.portrait).decode(),json.dumps(opened))
        self.assertNotIn('request', self.execute('meeting-status',self.key)['meeting'])
        with self.assertRaises(ValueError): self.challenge('meeting-share',self.key)
        claim = self.reader('claim')
        self.assertEqual(self.reader(),{'state':'PENDING'})
        expected = dict(id=self.key, purpose=PURPOSE, relyingParty='Testkontor 1', **claim)
        self.assertEqual(self.execute('meeting-status',self.key)['meeting']['request'],expected)
        challenge = self.challenge('meeting-share',self.key)
        payload = json.loads(base64.b64decode(challenge['signingInput']))
        for k in ('purpose','code','relyingParty'): self.assertEqual(payload[k],expected[k])
        self.wallet.execute(self.sign(challenge))
        delivery = self.reader()
        result = json.loads(base64.b64decode(delivery['payload']))
        self.assertEqual(set(result),{'type','issuer','audience','code','id','nonce','issuedAt','expiresAt',
                                      'displayName','portrait','mimeType','photoDate'})
        self.assertEqual(base64.b64decode(result['portrait']),self.doc.portrait)
        self.assertEqual(self.execute('snapshot')['events'][0]['kind'],'MEETING_SHARED')
        verify = """import {configuration, verifyDelivery} from './meeting-reader/reader.mjs';
            const {delivery, session, config, now}=JSON.parse((await import('node:fs')).readFileSync(0,'utf8'));
            const info=verifyDelivery(delivery,session,configuration(config),now);
            if(info.displayName !== 'ALICE SYNTHETIC') throw Error();
        """
        subprocess.run(['node','--input-type=module','-e',verify],check=True,cwd=Path(__file__).parent,
            input=json.dumps(dict(delivery=delivery, session=dict(id=self.key,nonce=self.nonce,**claim),
                config=dict(issuer=self.wallet.origin, audience='desk-1',publicKey=self.issuer['public'],secret=self.secret),
                now=self.now)).encode())
        with self.assertRaises(ValueError): self.reader()

    def test_client_cannot_invent_evidence_or_reuse_pilot_status(self):
        self.enroll(False)
        self.provider.assert_not_called()
        self.assertFalse(self.execute('snapshot')['hasMeetingPortrait'])
        with self.assertRaises(ValueError): self.execute('meeting-open')
        self.wallet.meetings = None
        with self.assertRaises(ValueError): self.challenge('meeting-open')
        with self.assertRaises(ValueError): self.wallet.enroll(self.second['publicKey'],self.doc,meeting_read_at=self.now)

    def test_photo_evidence_must_be_current_authentic_and_exactly_bound(self):
        for invalid in [dict(level=2),dict(level=True),dict(level=5),dict(photoDate='2021-12-14'),
                        dict(photoDate='2026-12-16'),dict(photoDate=''),dict(identifiedAt=self.now-301),
                        dict(validUntil=self.now),dict(nonce=''),dict(portraitDigest='0'*64),
                        dict(identityDigest=''),dict(origin='https://else.invalid'),dict(credentialId='a'*64)]:
            self.override = invalid
            with self.subTest(invalid=invalid), self.assertRaises(ValueError): self.enroll()
        self.provider.side_effect = lambda *_: {'payload':encode({}), 'signature':'FAKE'}
        with self.assertRaises(ValueError): self.enroll()
        with self.wallet.transaction() as db:
            self.assertEqual(0,db.execute('SELECT COUNT(*) FROM credentials').fetchone()[0])

    def test_new_reader_and_replay_cannot_consume(self):
        self.enroll()
        self.claim()
        with self.assertRaises(ValueError): self.reader('claim')
        with self.assertRaises(ValueError): self.challenge('approve',self.key)
        challenge = self.challenge('meeting-share',self.key)
        with self.assertRaises(ValueError): self.wallet.execute(self.sign(challenge,self.second))
        with self.assertRaises(ValueError): self.wallet.execute(self.sign(challenge))
        self.assertEqual(self.reader(),{'state':'PENDING'})
        self.execute('meeting-share', self.key)
        with self.assertRaises(ValueError): self.reader(nonce='a'*64)
        with self.assertRaises(ValueError): self.service.reader('/meeting/collect','desk-2',dict(id=self.key,nonce=self.nonce))
        def collect(_):
            try: return self.reader()['state']
            except ValueError: return 'rejected'
        with ThreadPoolExecutor(4) as pool:
            self.assertEqual(list(pool.map(collect,range(4))).count('READY'),1)

    def test_cancel_replacement_restart_and_expiry(self):
        self.enroll()
        self.claim()
        old = self.key
        self.claim()
        with self.assertRaises(ValueError): self.reader(id=old)
        self.execute('meeting-cancel', self.key)
        with self.assertRaises(ValueError): self.reader()
        self.claim()
        self.now += 90
        with self.assertRaises(ValueError): self.reader()
        self.claim()
        restarted = Meetings(self.wallet,self.config,self.pairing)
        with self.assertRaises(ValueError):
            restarted.reader('/meeting/collect','desk-1',dict(id=self.key,nonce=self.nonce))

    def test_active_alone_never_confers_issuance_assurance(self):
        self.approved()
        self.issued = {'level':2}
        with self.assertRaises(ValueError): self.reader()
        self.issued = {}
        with self.assertRaises(ValueError): self.reader()

    def test_revoke_during_issuance_lookup_blocks_delivery(self):
        self.approved()
        def revoke(*args):
            self.wallet.revoke(self.ident)
            return self.proof(*args)
        self.provider.side_effect = revoke
        with self.assertRaises(ValueError): self.reader()
        self.assertFalse(self.execute('snapshot')['hasMeetingPortrait'])

    def test_age_rechecked_on_delivery_and_leap_day(self):
        check_age('2020-02-29',epoch('2025-02-28T23:59:59'))
        with self.assertRaises(ValueError): check_age('2020-02-29',epoch('2025-03-01'))
        self.override = {'photoDate':'2021-12-15'}
        self.approved()
        self.now += 31
        with self.assertRaises(ValueError): self.reader()

    def test_deletion_after_approval_removes_only_the_optional_image(self):
        self.approved()
        self.assertFalse(self.execute('meeting-delete')['hasMeetingPortrait'])
        with self.assertRaises(ValueError): self.reader()
        self.assertEqual(self.execute('snapshot')['state'],'ACTIVE')
        with self.wallet.transaction() as db:
            self.assertFalse(meeting_store.exists(db,self.ident))

    def test_wsgi_reader_needs_separate_secret_and_bound_origin(self):
        self.enroll()
        self.key = self.execute('meeting-open')['meeting']['id']
        def post(auth, origin=None):
            data = json.dumps(dict(id=self.key, nonce=self.nonce)).encode()
            env = {'REQUEST_METHOD':'POST','PATH_INFO':'/meeting/claim','HTTP_HOST':'localhost:8765',
                   'wsgi.url_scheme':'https','HTTP_AUTHORIZATION':'Bearer '+auth,
                   'HTTP_ORIGIN':origin or self.wallet.origin,'CONTENT_TYPE':'application/json',
                   'CONTENT_LENGTH':str(len(data)),'REMOTE_ADDR':'127.0.0.1','wsgi.input':io.BytesIO(data)}
            reply = []
            with redirect_stdout(io.StringIO()) as logs:
                body = b''.join(self.app(env,lambda status,headers:reply.append((int(status[:3]),dict(headers)))))
            for private in [self.key,self.secret,self.nonce]: self.assertNotIn(private, logs.getvalue())
            self.assertEqual(reply[0][1]['Cache-Control'],'no-store')
            return reply[0][0], json.loads(body)
        self.assertEqual(post(self.pairing)[0],403)
        self.assertEqual(post(self.secret,'https://evil.invalid')[0],403)
        code, result = post(self.secret)
        self.assertEqual(code,200)
        self.assertEqual(set(result),{'code','expiresAt'})
        self.assertEqual(post(self.secret)[0],400)

    def test_notice_receipt_and_withdrawal(self):
        from enrollment_policy import EnrollmentPolicy
        from test_enrollment_policy import fixture_policy
        fixture = fixture_policy()
        fixture['notice'].update(notBefore=self.now-60, notAfter=self.now+600)
        policy = EnrollmentPolicy(fixture, clock=lambda:self.now)
        attester = Mock()
        attester.check.side_effect = lambda operation, **kw: ({'publicKey':'key'} if operation=='attestation'
            else {'signCount':kw['signCount']+1})
        native = NativeSessions(attester,lambda _:self.doc,None,None,wall_clock=lambda:self.now,
            wallet=self.wallet,chip_factory=ChipFixture,pose_order=fixture_order,enrollment_policy=policy,
            biometrics=lambda *_:([.95]*3,[.95]*3,[0,-.25,.25]))
        self.addCleanup(native.close)
        self.wallet.meetings = None
        self.assertNotIn('meetingPortraitAvailable', native.notice({}))
        self.wallet.meetings = self.service
        self.assertIs(native.notice({})['meetingPortraitAvailable'],True)
        start = native.start()
        registered = native.register(dict(id=start['id'],keyId='test',attestation='test'))
        receipt = secrets.token_hex(32)
        consent = signed(start['id'], registered | dict(devicePublicKey=self.device['publicKey'], receipt=receipt,
            acceptance=dict(termsAccepted=True,biometricsAccepted=True,policyDigest=policy.digest)))
        consent['deviceProof'] = crypt(op='sign',key=self.device['privateKey'],payload=consent['payload'])
        response = native.consent(consent)
        frame = capture_ready(native,dict(id=start['id'],nonce=response['nonce']),dict(sod='YQ==',dg1='YQ==',
            dg2='YQ==',dg14='YQ==',devicePublicKey=self.device['publicKey'],meetingPortrait=True))
        self.ident = native.finish(signed(start['id'], frame))['credential']['id']
        self.wallet.activate(self.ident, 'SYNTHETIC_01')
        self.claim()
        raw = encode(dict(action='withdraw-enrollment-consent',receipt=receipt,origin=self.wallet.origin))
        native.withdraw(dict(publicKey=self.device['publicKey'],payload=raw,
                             signature=crypt(op='sign',key=self.device['privateKey'],payload=raw)))
        self.assertFalse(self.execute('snapshot')['hasMeetingPortrait'])
        with self.assertRaises(ValueError): self.reader()

    def test_complete_local_tls_exchange(self):
        """Real Node reader -> HTTPS -> Runtime. Device API uses the same server and synthetic keys."""
        import http.client
        import os
        import ssl
        import threading
        import time
        from wsgiref.simple_server import make_server, WSGIRequestHandler
        class Handler(WSGIRequestHandler):
            def get_environ(self):
                return super().get_environ() | {'HTTPS':'on'}
            def log_message(self,*args): pass
        with tempfile.TemporaryDirectory() as directory:
            cert, key = Path(directory)/'tls.crt', Path(directory)/'tls.key'
            subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1',
                '-subj','/CN=127.0.0.1','-addext','subjectAltName=IP:127.0.0.1',
                '-keyout',key,'-out',cert],check=True,capture_output=True)
            ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            ctx.load_cert_chain(cert,key)
            server = make_server('127.0.0.1',0,self.app,handler_class=Handler)
            self.addCleanup(server.server_close)
            server.socket = ctx.wrap_socket(server.socket,server_side=True)
            port = server.server_port
            origin = f'https://127.0.0.1:{port}'
            self.wallet.origin = origin
            server.set_app(Runtime(None,self.wallet,origin,self.pairing))
            self.wallet.clock = time.time
            self.now = int(time.time())
            self.override = {'photoDate': datetime.fromtimestamp(self.now,timezone.utc).date().isoformat()}
            self.enroll()
            threading.Thread(target=server.serve_forever,daemon=True).start()
            self.addCleanup(server.shutdown)
            def post(path, body):
                client = http.client.HTTPSConnection('127.0.0.1',port,timeout=10,context=ssl.create_default_context(cafile=cert))
                try:
                    client.request('POST','/wallet/'+path,json.dumps(body),
                        {'Origin':origin,'X-CSRF-Token':self.pairing,'Content-Type':'application/json'})
                    response = client.getresponse()
                    self.assertEqual(response.status,200)
                    return json.loads(response.read())
                finally: client.close()
            def device(action, meeting_id=None):
                challenge = post('challenge',dict(credentialId=self.ident,action=action,requestId=meeting_id))
                return post('execute',self.sign(challenge))
            meeting_id = device('meeting-open')['meeting']['id']
            script = """
                import {configuration,newReader} from './meeting-reader/reader.mjs';
                import {createInterface} from 'node:readline';
                const lines = createInterface({input:process.stdin})[Symbol.asyncIterator]();
                const {config,qr}=JSON.parse((await lines.next()).value);
                const read=newReader(configuration(config));
                const {code, handle}=await read('/claim',{qr});
                if(!(await read('/collect',{handle})).waiting) throw Error();
                console.log(code);
                await lines.next();
                const result=await read('/collect',{handle});
                if(result.displayName !== 'ALICE SYNTHETIC') throw Error();
                console.log(result.portrait);
            """
            config = dict(issuer=origin,audience='desk-1',publicKey=self.issuer['public'],secret=self.secret)
            with subprocess.Popen(['node','--input-type=module','-e',script],cwd=Path(__file__).parent,
                    env=dict(os.environ,NODE_EXTRA_CA_CERTS=str(cert)),text=True,stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE) as node:
                try:
                    node.stdin.write(json.dumps(dict(config=config,qr='tjipp:meeting:v1:'+meeting_id))+'\n')
                    node.stdin.flush()
                    code = node.stdout.readline().strip()
                    self.assertRegex(code,'^[0-9]{6}$')
                    details = device('meeting-status',meeting_id)['meeting']['request']
                    self.assertEqual(details['code'],code)
                    device('meeting-share',meeting_id)
                    output,_ = node.communicate('collect\n',timeout=15)
                    self.assertEqual(node.returncode,0)
                    self.assertEqual(base64.b64decode(output.strip(),validate=True),self.doc.portrait)
                finally:
                    if node.poll() is None: node.kill()

    def test_separate_keys_and_unambiguous_recipients(self):
        for config in [dict(self.config, anchor=self.issuer['public']),
                       dict(self.config, readers=[]),
                       dict(self.config, readers=self.config['readers']*2),
                       dict(self.config, readers=[dict(self.config['readers'][0], secret=self.pairing)]),
                       dict(self.config, readers=[dict(self.config['readers'][0], name='name\u202e')])]:
            with self.assertRaises(ValueError): Meetings(self.wallet, config, self.pairing)

    def test_approval_challenge_rejected_after_delete_or_expiry(self):
        self.enroll()
        self.claim()
        consumed = self.sign(self.challenge('meeting-share',self.key))
        self.now += 60
        with self.assertRaises(ValueError): self.wallet.execute(consumed)
        self.assertEqual(self.reader(), {'state':'PENDING'})
        second = self.sign(self.challenge('meeting-share',self.key))
        self.execute('meeting-delete')
        with self.assertRaises(ValueError): self.wallet.execute(second)
        with self.assertRaises(ValueError): self.reader()

    def test_expired_credential_fails_even_after_approval(self):
        self.approved()
        with self.wallet.transaction() as db:
            db.execute('UPDATE credentials SET expires=? WHERE id=?',(self.now,self.ident))
        with self.assertRaises(ValueError): self.reader()
        with self.wallet.transaction() as db:
            self.assertFalse(db.execute("SELECT 1 FROM events WHERE kind='MEETING_SHARED'").fetchone())

    def test_old_approval_cannot_survive_device_replacement(self):
        self.approved()
        other = self.wallet.enroll(self.second['publicKey'],self.doc)['id']
        self.wallet.activate(other,'SYNTHETIC_02')
        with self.assertRaises(ValueError): self.reader()
        self.assertEqual(self.execute('snapshot')['state'],'REVOKED')

    def test_invalid_signature_and_evidence_outage_reject_without_releasing(self):
        self.approved()
        self.provider.side_effect = OSError('synthetic unavailable')
        with self.assertRaises(OSError): self.reader()
        with self.assertRaises(ValueError): self.reader()
        self.provider.side_effect = self.proof
        self.claim()
        self.execute('meeting-share',self.key)
        def wrong_key(socket, query):
            proof = self.proof(socket, query)
            proof['signature'] = crypto('sign',signer=self.issuer['private'],payload=proof['payload'])
            return proof
        self.provider.side_effect = wrong_key
        with self.assertRaises(ValueError): self.reader()
        self.assertFalse(any(event['kind']=='MEETING_SHARED' for event in self.execute('snapshot')['events']))
