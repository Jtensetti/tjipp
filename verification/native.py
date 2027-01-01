import base64
from functools import wraps
import json
import logging
import math
from pathlib import Path
import secrets
import subprocess
import sys
import threading
import time
import weakref

POSES=('front','right','left')
# Experimental pose limits in inter-eye distances (face.pose_ratio); calibration is pending like the score limits.
POSE_FRONT_MAX=0.12
POSE_SIDE_MIN=0.07
POSE_SPREAD_MIN=0.20

def random_pose_order():
    return secrets.SystemRandom().sample(POSES,3)

def check_poses(order,ratios,direction=False):
    """Server-side check of the requested head turns from landmark parallax, independent of the app's guide.

    The frontal frame must be frontal; the two turned frames must be turned clearly and to opposite sides.
    A flat photo or screen cannot produce this parallax. With direction=True the turn direction is also checked
    against the unmirrored-camera convention (right turn = negative ratio); enable after physical calibration.
    """
    if sorted(order)!=sorted(POSES) or len(ratios)!=3:return False
    if any(isinstance(r,bool) or not isinstance(r,(int,float)) or not math.isfinite(r) or abs(r)>2 for r in ratios):return False
    pose=dict(zip(order,ratios));front,right,left=pose['front'],pose['right'],pose['left']
    if abs(front)>POSE_FRONT_MAX:return False
    for side in (right,left):
        if abs(side)<max(POSE_SIDE_MIN,abs(front)+0.05):return False
    if right*left>=0 or abs(right-left)<POSE_SPREAD_MIN:return False
    return not direction or (right<0<left)

def unique_object(pairs):
    result={}
    for key,value in pairs:
        if key in result:raise ValueError('duplicate field')
        result[key]=value
    return result

class AppAttest:
    def __init__(self,team,bundle,development=False):
        self.config={'teamIdentifier':team,'bundleIdentifier':bundle,'allowDevelopmentEnvironment':development}
    def check(self,operation,**data):
        result=subprocess.run(['node',str(Path(__file__).parent/'attest.mjs')],
            input=json.dumps({**data,**self.config,'operation':operation}).encode(),
            stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=15,check=False)
        if result.returncode!=0:raise ValueError('App Attest rejected')
        return json.loads(result.stdout)

def session_operation(method):
    @wraps(method)
    def call(self,*args,**kwargs):
        # The runtime already admits one native operation at a time. Share the
        # same lifetime lock with idle cleanup, including direct/lab callers.
        with self.session_lock:
            if self.stopped.is_set():raise ValueError('sessions closed')
            try:return method(self,*args,**kwargs)
            finally:self.expire()
    return call


def sweep_sessions(reference,stopped,interval):
    # Do not keep a discarded application alive just because its sweeper exists.
    while not stopped.wait(interval):
        sessions=reference()
        if sessions is None:return
        try:
            sessions.expire()
            sessions.expire_reviews()
        except Exception:
            logging.getLogger(__name__).error('Registration session cleanup failed')
        finally:del sessions


class NativeSessions:
    def __init__(self,attest,passport,matcher,pad,clock=time.monotonic,wallet=None,chip_factory=None,biometrics=None,
                 pose_order=random_pose_order,pose_direction=False,pose_enforced=True,wall_clock=time.time,enrollment_policy=None,
                 cleanup_interval=5,android=None,document_issuance=False):
        if (type(cleanup_interval) not in (int,float) or not math.isfinite(cleanup_interval)
                or not .01<=cleanup_interval<=60):raise ValueError('cleanup interval')
        self.attest,self.passport,self.matcher,self.pad,self.clock=attest,passport,matcher,pad,clock
        # Android needs consent, a wallet and enforced pose checks: there is no App Attest counter or pilot path.
        if android is not None and (wallet is None or enrollment_policy is None or pose_enforced is not True):
            raise ValueError('Android enrollment requires consent, wallet and enforced checks')
        if type(document_issuance) is not bool or (document_issuance and (
                wallet is None or chip_factory is None or enrollment_policy is None or pose_enforced is not True
                or biometrics is None or (isinstance(attest, AppAttest) and attest.config['allowDevelopmentEnvironment']))):
            raise ValueError('issuance requires production proofing and consent')
        self.document_issuance = document_issuance
        self.android=android
        self.wallet=wallet
        self.enrollment_policy=enrollment_policy
        self.wall_clock=wall_clock
        self.pose_order,self.pose_direction,self.pose_enforced=pose_order,pose_direction,pose_enforced
        self.biometrics=biometrics
        self.chip_factory=chip_factory
        self.pending={}
        self.session_lock=threading.RLock()
        self.stopped=threading.Event()
        self.next_review_sweep = 0
        self.sweeper=threading.Thread(target=sweep_sessions,args=(weakref.ref(self),self.stopped,cleanup_interval),
            name='openid-registration-cleanup',daemon=True)
        self.sweeper.start()
    @session_operation
    def start(self):
        if self.enrollment_policy is not None:self.enrollment_policy.require_current()
        guard=getattr(self.wallet,'enrollment_available',None) if self.wallet is not None else None
        if guard is not None:guard()
        self.expire()
        if len(self.pending)>=16:raise ValueError('too many sessions')
        ident=secrets.token_urlsafe(32);challenge=secrets.token_urlsafe(32)
        self.pending[ident]={'challenge':challenge,'expires':self.clock()+300,'phase':'attestation'}
        return {'id':ident,'challenge':challenge}
    def discard(self,ident):
        with self.session_lock:
            value=self.pending.pop(ident,None)
            if value:
                chip=value.pop('chip',None)
                value.clear()
                if chip is not None:chip.close()
    def expire(self):
        with self.session_lock:
            now=self.clock()
            for ident,value in list(self.pending.items()):
                if value['expires']<=now or (value['phase']=='chip' and value['chipExpires']<=now):
                    try:self.discard(ident)
                    except Exception:logging.getLogger(__name__).error('Registration session cleanup failed')
    def expire_reviews(self):
        # The cluster runs its own maintenance role. No operator rights in the API.
        if not self.document_issuance or self.clock() < self.next_review_sweep: return
        from wallet import Wallet
        if type(self.wallet) is not Wallet: return
        import manual_review
        with self.wallet.transaction() as db:
            removed = manual_review.expire(db, int(self.wallet.clock()))
        self.next_review_sweep = self.clock() + (0 if removed == 100 else 60)

    def keep(self,ident,pending):
        if self.stopped.is_set() or pending['expires']<=self.clock():
            chip=pending.pop('chip',None);pending.clear()
            if chip is not None:chip.close()
            raise ValueError('session expired')
        self.pending[ident]=pending
    def live(self,pending):
        if self.stopped.is_set() or pending['expires']<=self.clock():raise ValueError('session expired')
        if 'androidKey' in pending:self.android.current()
    def close(self):
        self.stopped.set()
        with self.session_lock:
            for ident in list(self.pending):self.discard(ident)
        if threading.current_thread() is not self.sweeper:self.sweeper.join(timeout=2)
    def current(self,ident,phase):
        if not isinstance(ident,str):raise ValueError('session rejected')
        value=self.pending.get(ident)
        if value is None or value['expires']<=self.clock() or value['phase']!=phase:
            self.discard(ident);raise ValueError('session rejected')
        return value
    @session_operation
    def register(self,request):
        if request.get('platform')=='android':return self.register_android(request)
        if set(request)!={'id','keyId','attestation'} or self.attest is None:raise ValueError('fields')
        ident=request['id'];pending=self.current(ident,'attestation')
        self.pending.pop(ident) # Consume on all validation failures.
        if not isinstance(request['attestation'],str) or len(request['attestation'])>50000:raise ValueError('size')
        result=self.attest.check('attestation',attestation=request['attestation'],keyId=request['keyId'],challenge=pending['challenge'])
        pending.update({'phase':'consent' if self.enrollment_policy is not None else 'document',
            'publicKey':result['publicKey'],'nonce':secrets.token_urlsafe(32),'signCount':0})
        self.keep(ident,pending)
        return {'id':ident,'nonce':pending['nonce']}
    def register_android(self,request):
        import android_enrollment
        ident=request.get('id');pending=self.current(ident,'attestation')
        self.pending.pop(ident) # Consume on all validation failures.
        if self.android is None or self.enrollment_policy is None:raise ValueError('Android enrollment unavailable')
        self.enrollment_policy.require_current()
        key=android_enrollment.register(request,pending,self.android.current(),int(self.wall_clock()))
        pending.update(phase='consent',publicKey=request['devicePublicKey'],androidKey=key,nonce=secrets.token_urlsafe(32))
        self.keep(ident,pending)
        return {'id':ident,'nonce':pending['nonce']}
    def verify_assertion(self,request,pending,raw):
        if 'androidKey' in pending:
            # No App Attest counter: each phase consumes its nonce, which is inside these exact bytes.
            import android_enrollment
            self.live(pending)
            android_enrollment.verify_signature(pending['androidKey'],request['assertion'],raw)
            return
        checked=self.attest.check('assertion',assertion=request['assertion'],payload=request['payload'],
            publicKey=pending['publicKey'],signCount=pending['signCount'])
        if type(checked['signCount']) is not int or checked['signCount']<=pending['signCount']:raise ValueError('counter')
        pending['signCount']=checked['signCount']
    def signed(self,request,pending,limit):
        raw=base64.b64decode(request['payload'],validate=True)
        if len(raw)>limit or not isinstance(request['assertion'],str) or len(request['assertion'])>10000:raise ValueError('size')
        self.verify_assertion(request,pending,raw)
        data=json.loads(raw,object_pairs_hook=unique_object)
        if not isinstance(data,dict) or data.get('id')!=request['id'] or data.get('nonce')!=pending['nonce']:
            raise ValueError('capture binding')
        # The attested Android key is the holder key; a different one cannot be enrolled.
        if ('androidKey' in pending and pending['phase'] in ('consent','document')
                and data.get('devicePublicKey')!=pending['publicKey']):raise ValueError('Android attested key substitution')
        return data
    @session_operation
    def notice(self,request):
        if request or self.enrollment_policy is None:raise ValueError('enrollment policy required')
        response = self.enrollment_policy.public()
        if self.document_issuance: response['manualReviewAvailable'] = True
        if self.pose_enforced and getattr(self.wallet, 'meetings', None) is not None:
            response['meetingPortraitAvailable'] = True
        return response
    @session_operation
    def consent(self,request):
        if set(request)!={'id','payload','assertion','deviceProof'}:raise ValueError('fields')
        ident=request['id'];pending=self.current(ident,'consent');self.pending.pop(ident)
        if self.enrollment_policy is None or self.wallet is None:raise ValueError('enrollment policy required')
        data=self.signed(request,pending,4096)
        self.live(pending)
        if set(data)!={'id','nonce','devicePublicKey','acceptance','receipt'}:raise ValueError('consent fields')
        choice = self.enrollment_policy.acceptance(data['acceptance'])
        if choice.get('manualReview'):
            if not self.document_issuance: raise ValueError('manual review unavailable')
            pending['manualReview'] = True
        if not isinstance(request['deviceProof'],str) or len(request['deviceProof'])>256:
            raise ValueError('device proof size')
        # Verify the device signature over the exact attested choice bytes.
        # A substituted public key cannot be enrolled by an attested app instance.
        self.wallet.crypto('verify',publicKey=data['devicePublicKey'],payload=request['payload'],
            signature=request['deviceProof'])
        receipt=self.wallet.record_acceptance(data['devicePublicKey'],self.enrollment_policy,
            {'payload':request['payload'],'assertion':request['assertion'],'appPublicKey':pending['publicKey']},data['receipt'])
        pending.update(phase='document',nonce=secrets.token_urlsafe(32),
            acceptanceReceipt=receipt,devicePublicKey=data['devicePublicKey'])
        self.keep(ident,pending)
        return {'id':ident,'nonce':pending['nonce'],'receipt':receipt}
    @session_operation
    def withdraw(self,request):
        if self.wallet is None:raise ValueError('wallet required')
        result=self.wallet.withdraw_acceptance(request)
        for ident,value in list(self.pending.items()):
            if value.get('acceptanceReceipt')==result['receipt']:self.discard(ident)
        return result
    def require_acceptance(self,pending):
        self.live(pending)
        if self.enrollment_policy is not None:
            self.enrollment_policy.require_current()
            self.wallet.require_acceptance(pending['acceptanceReceipt'],pending['devicePublicKey'])
    @session_operation
    def begin_chip(self,request):
        if set(request)!={'id','payload','assertion'}:raise ValueError('fields')
        ident=request['id'];pending=self.current(ident,'document');self.pending.pop(ident)
        if self.chip_factory is None:raise ValueError('server chip authentication required')
        data=self.signed(request,pending,3_000_000)
        expected={'id','nonce','sod','dg1','dg2','dg14'}
        if 'meetingPortrait' in data:
            if (pending.get('manualReview') or data['meetingPortrait'] is not True or 'devicePublicKey' not in data
                    or getattr(self.wallet, 'meetings', None) is None or not self.pose_enforced):
                raise ValueError('meeting enrollment unavailable')
            expected.add('meetingPortrait')
            pending['meetingReadAt'] = int(self.wall_clock())
        if 'devicePublicKey' in data:
            expected.add('devicePublicKey')
            if self.wallet is None:raise ValueError('wallet not configured')
        if set(data)!=expected:raise ValueError('fields')
        if self.enrollment_policy is not None:
            if data.get('devicePublicKey')!=pending['devicePublicKey']:raise ValueError('consent key binding')
        self.require_acceptance(pending)
        for key,limit in [('sod',65536),('dg1',4096),('dg2',2_000_000),('dg14',16384)]:
            if not 0<len(base64.b64decode(data[key],validate=True))<=limit:raise ValueError('document size')
        document=self.passport(data)
        if 'meetingReadAt' in pending and document.national_id:
            raise ValueError('meeting portrait unavailable for national ID')
        self.live(pending)
        if self.wallet is not None: document.require_current_revocation(self.wall_clock())
        chip=self.chip_factory(data)
        try:
            result=chip.next()
            if result.get('type')!='command':raise ValueError('chip exchange required')
            pending.update(phase='chip',document=document,devicePublicKey=data.get('devicePublicKey'),
                chip=chip,chipToken=secrets.token_urlsafe(32),chipExpires=self.clock()+75,sequence=result['sequence'])
            self.keep(ident,pending)
            return {**result,'id':ident,'chipToken':pending['chipToken']}
        except BaseException:
            chip.close()
            raise
    @session_operation
    def chip_step(self,request):
        if set(request)!={'id','chipToken','sequence','response'}:raise ValueError('fields')
        ident=request['id'];pending=self.current(ident,'chip')
        try:
            self.require_acceptance(pending)
            if (not isinstance(request['chipToken'],str) or not secrets.compare_digest(request['chipToken'],pending['chipToken'])
                    or pending['chipExpires']<=self.clock() or type(request['sequence']) is not int
                    or request['sequence']!=pending['sequence']):raise ValueError('chip binding')
            if not isinstance(request['response'],str) or len(request['response'])>5464:raise ValueError('chip response')
            result=pending['chip'].next(request['response'],request['sequence'])
            self.live(pending)
            if pending['chipExpires']<=self.clock():raise ValueError('chip timeout')
            if result.get('type')=='verified':
                pending.pop('chip').close()
                # The app learns the head-turn order only now, after the chip check: frames prepared earlier
                # must match an order chosen by the server for this session.
                order=list(self.pose_order())
                if sorted(order)!=sorted(POSES):raise ValueError('pose order')
                pending.update(phase='capture',nonce=secrets.token_urlsafe(32),poses=order)
                return {'type':'verified','id':ident,'nonce':pending['nonce'],'frameCount':3,'poses':order,
                        **({'manualReview':True} if pending.get('manualReview') else {})}
            pending['sequence']=result['sequence']
            return result
        except BaseException:
            self.discard(ident)
            raise
    @session_operation
    def cancel(self,request):
        if set(request)!={'id','chipToken'}:raise ValueError('fields')
        ident=request['id'];pending=self.pending.get(ident) if isinstance(ident,str) else None
        if (pending is None or not isinstance(request['chipToken'],str)
                or not secrets.compare_digest(request['chipToken'],pending.get('chipToken',''))):raise ValueError('chip binding')
        self.discard(ident)
        return {'cancelled':True}
    @session_operation
    def finish(self,request):
        if set(request)!={'id','payload','assertion'}:raise ValueError('fields')
        ident=request['id'];pending=self.current(ident,'capture');self.pending.pop(ident)
        data=self.signed(request,pending,10_000_000)
        self.require_acceptance(pending)
        if set(data)!={'id','nonce','frames'}:raise ValueError('fields')
        if not isinstance(data['frames'],list) or len(data['frames'])!=3:raise ValueError('frames')
        frames=[base64.b64decode(frame,validate=True) for frame in data['frames']]
        if any(not 0<len(frame)<=2_000_000 for frame in frames):raise ValueError('frame size')
        if len(set(frames))!=3:raise ValueError('duplicate frames')
        document=pending['document']
        if self.wallet is not None: document.require_current_revocation(self.wall_clock())
        if pending.get('manualReview'):
            # No face decoder, inference, liveness model or automated pose scoring on this branch.
            if not self.document_issuance: raise ValueError('manual review unavailable')
            from manual_review import prepare
            evidence = prepare(document.portrait, frames, pending['poses'])
            self.require_acceptance(pending)
            credential = self.wallet.enroll(pending['devicePublicKey'], document,
                acceptance_receipt=pending['acceptanceReceipt'], issuance='manual', review=evidence)
            return {'checksPassed':True, 'passiveAuthentication':True,
                ('androidKeyAttestation' if 'androidKey' in pending else 'appAttest'):True,
                'chipAuthentication':'SERVER_VERIFIED_CA','revocation':document.revocation,
                'poseCheck':'NOT_PERFORMED', 'manualReview':True, 'issuanceEnabled':False,
                'credential':credential}
        portrait=document.portrait
        # Persistent per-document limit: a stolen passport cannot be used to tune attacks against the thresholds.
        limiter=getattr(self.wallet,'biometric_attempt',None) if self.wallet is not None else None
        remaining=limiter(document) if limiter is not None else None
        face_scores=[];pad_scores=[];poses=[]
        if self.biometrics is not None:
            result=self.biometrics(portrait,frames)
            if len(result)!=3:raise ValueError('model result count')
            face_scores,pad_scores,poses=result
            if len(face_scores)!=3 or len(pad_scores)!=3 or len(poses)!=3:raise ValueError('model result count')
        else:
            for frame in frames:
                face_scores.append(self.matcher.compare(portrait,frame))
                image,face=self.matcher.decode_face(frame)
                pad_scores.append(self.pad.score(image,face))
                poses.append(self.matcher.pose_ratio(face))
        if any(isinstance(score,bool) or not math.isfinite(score) or not -1 <= score <= 1 for score in face_scores) or any(
            isinstance(score,bool) or not math.isfinite(score) or not 0 <= score <= 1 for score in pad_scores): raise ValueError('invalid model score')
        if any(isinstance(r,bool) or not isinstance(r,(int,float)) or not math.isfinite(r) for r in poses):raise ValueError('invalid pose')
        pose_passed=check_poses(pending['poses'],poses,self.pose_direction)
        if not self.pose_enforced:
            # Calibration mode: only the outcome is logged, never ratios, scores or images.
            print(json.dumps({'event':'pose_check','result':'PASSED' if pose_passed else 'FAILED'}),file=sys.stderr,flush=True)
        # Experimental thresholds; calibration is pending.
        self.require_acceptance(pending)
        passed=min(face_scores)>=0.5 and min(pad_scores)>=0.8 and (pose_passed or not self.pose_enforced)
        credential=None
        if passed and pending['devicePublicKey'] is not None:
            enrollment = ({'acceptance_receipt': pending['acceptanceReceipt']}
                if self.enrollment_policy is not None else {})
            if self.document_issuance: enrollment['issuance'] = 'automatic'
            if 'meetingReadAt' in pending: enrollment['meeting_read_at'] = pending['meetingReadAt']
            credential = self.wallet.enroll(pending['devicePublicKey'], document, **enrollment)
        # No raw scores to the client: they would be an oracle for tuning a presentation or morphing attack.
        return {'checksPassed':passed,'passiveAuthentication':True,
            ('androidKeyAttestation' if 'androidKey' in pending else 'appAttest'):True,
            'chipAuthentication':'SERVER_VERIFIED_CA','revocation':document.revocation,
            'poseCheck':'PASSED' if pose_passed else 'FAILED',
            'policy':'TJIPP_FACE_PAD_POSE_V1' if self.document_issuance else 'EXPERIMENTAL_0.5_FACE_0.8_PAD_POSE_V1',
            'issuanceEnabled':self.document_issuance and credential is not None and credential['state']=='ACTIVE',
            'credential':credential,
            **({'attemptsRemaining':remaining} if remaining is not None else {})}
