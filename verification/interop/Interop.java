/** Local test transport only. Keys and all identity inputs are synthetic. */
package se.folkidentitet.tjipp;
import org.json.*;
import java.util.*;
import java.io.*;
import java.security.*;
import java.security.spec.*;
import java.nio.charset.StandardCharsets;
import javax.crypto.KeyGenerator;

public class Interop {
    static BufferedReader input=new BufferedReader(new InputStreamReader(System.in));
    static Api api;
    static PrivateKey key;
    static PublicKey pub;
    static JSONObject post(String path,JSONObject request) throws Exception {
        if(api!=null) {
            for(Api.Route route:Api.Route.values()) {
                if(route.path.equals(path)) return api.post(route,request);
            }
            throw new IllegalArgumentException("Unrecognized route");
        }
        System.out.println(new JSONObject().put("path",path).put("request",request));
        JSONObject reply=new JSONObject(input.readLine());
        JSONObject body=reply.getJSONObject("body");
        if(reply.getInt("status")==403 && body.optString("error").startsWith("PIN_"))
            throw new Api.Refused(body.getString("error"),body.optInt("attemptsRemaining",-1));
        if(reply.getInt("status")!=200) throw new IOException("HTTP "+reply.getInt("status"));
        return body;
    }
    static byte[] sign(byte[] data) throws Exception {
        Signature op=Signature.getInstance("SHA256withECDSA");
        op.initSign(key);
        return KeyFormat.sign(op,pub,data);
    }
    static JSONObject signed(Enrollment f,String path,byte[] data) throws Exception {
        return post("/native/"+path,f.signed(data,sign(data)));
    }
    static void check(boolean value) { if(!value) throw new IllegalStateException("Unexpected wallet state"); }
    static Holder.Request find(Holder.Snapshot s,String id) {
        for(Holder.Request r:s.requests()) if(r.id().equals(id)) return r;
        throw new IllegalStateException("Request missing");
    }
    static Holder.Snapshot holder(String origin,String id,String action,Holder.Request request,String inspect,
                                  String pin,String newPin,long now) throws Exception {
        Holder.Operation w=new Holder.Operation(origin,id,action,request,inspect);
        byte[] raw=w.validate(post("/wallet/challenge",w.challengeRequest()),now);
        byte[] nonce=null,toSign=raw;
        if(w.usesCode()) {
            nonce=new byte[32];
            new SecureRandom().nextBytes(nonce);
            toSign=Holder.Operation.codeBytes(raw,nonce,pin,newPin);
        }
        Holder.Snapshot result=w.result(post("/wallet/execute",w.execute(sign(toSign),nonce,pin,newPin,now)),now);
        System.err.println(action+": "+result.state());
        return result;
    }
    static void requireLoopbackBuild() {
        if(!Api.ORIGIN.equals("https://lab.example.test:8765"))
            throw new IllegalStateException("Build with -Ptjipp.origin=https://lab.example.test:8765 first");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==2 && args[1].equals("--untrusted")) {
            requireLoopbackBuild();
            try {
                new Api("x".repeat(43)).post(Api.Route.NOTICE,new JSONObject());
                throw new IllegalStateException("Unknown test certificate was accepted");
            } catch(javax.net.ssl.SSLHandshakeException expected) {
                System.err.println("Unknown TLS certificate rejected");
                return;
            }
        }
        JSONObject fixture=new JSONObject(input.readLine());
        Base64.Decoder d=Base64.getDecoder();
        KeyFactory kf=KeyFactory.getInstance("EC");
        key=kf.generatePrivate(new PKCS8EncodedKeySpec(d.decode(fixture.getString("test"))));
        pub=kf.generatePublic(new X509EncodedKeySpec(d.decode(fixture.getString("devicePublicKey"))));
        byte[][] chain=new byte[3][];
        for(int i=0;i<3;i++) chain[i]=d.decode(fixture.getJSONArray("certificateChain").getString(i));
        Enrollment f=new Enrollment();
        String origin="https://127.0.0.1:8765";
        if(fixture.has("pairing")) {
            requireLoopbackBuild();
            origin=Api.ORIGIN;
            api=new Api(fixture.getString("pairing"));
            try {
                new Api("x".repeat(43)).post(Api.Route.NOTICE,new JSONObject());
                throw new IllegalStateException("Unpaired request accepted");
            } catch(IOException expected) { /* HTTP 403 checked by the fixture */ }
        }
        ConsentNotice notice=ConsentNotice.parse(post("/native/notice",new JSONObject()));
        String challenge=f.start(api==null?fixture:post("/native/start",new JSONObject()));
        String id=KeyFormat.id(pub.getEncoded());
        JSONObject proof=f.proof(pub.getEncoded(),chain,sign(challenge.getBytes(StandardCharsets.UTF_8)));
        String receipt=ConsentReceipt.generateId();
        byte[] choice=f.choice(post("/native/attest",proof),receipt,notice.acceptance(true,true));
        ConsentReceipt.Store store=new ConsentReceipt.Store(new File(args[0]),origin,KeyGenerator.getInstance("AES").generateKey());
        ConsentReceipt r=store.submit(id,notice,receipt);
        JSONObject ack=signed(f,"consent",choice);
        f.accepted(ack,receipt);
        store.update(r,ack,false);
        JSONObject data=new JSONObject();
        for(String name:new String[]{"sod","dg1","dg2","dg14"}) data.put(name,"YQ==");
        JSONObject first=signed(f,"chip/start",f.document(data));
        f.chip(first);
        JSONObject result=new PassportRelay(first).exchange(b->new byte[]{(byte)144,0},q->post("/native/chip/step",q));
        f.capture(result);
        f.finish(signed(f,"finish",f.frames(Arrays.asList(new byte[]{97},new byte[]{98},new byte[]{99}))));
        long now=fixture.getLong("now");
        check(holder(origin,id,"snapshot",null,null,null,null,now).state().equals("PENDING_REVIEW"));
        if(api==null) {
            // The operator activates; a local login and a federated signature with security code follow.
            System.out.println(new JSONObject().put("control","activate").put("credential",id));
            JSONObject ids=new JSONObject(input.readLine());
            Holder.Snapshot s=holder(origin,id,"snapshot",null,null,null,null,now);
            check(s.active() && s.identity()!=null);
            holder(origin,id,"approve",find(s,ids.getString("login")),null,null,null,now);
            holder(origin,id,"set-pin",null,null,null,"482916",now);
            Holder.Request signing=find(holder(origin,id,"inspect",null,ids.getString("sign"),null,null,now),ids.getString("sign"));
            check(signing.signing() && signing.needsCode());
            try {
                holder(origin,id,"sign",signing,null,"135790",null,now);
                throw new IllegalStateException("Wrong code accepted");
            } catch(Api.Refused expected) { check(expected.code.equals("PIN_INCORRECT") && expected.remaining==4); }
            Holder.Snapshot signed=holder(origin,id,"sign",signing,null,"482916",null,now);
            check(signed.codeSet() && !signed.codeLocked());
            System.err.println("Login, security code and signature confirmed");
        }
        check(holder(origin,id,"revoke",null,null,null,null,now).revoked());
        byte[] withdrawal=store.read().get(0).withdrawalPayload(origin);
        store.update(r,post("/native/withdraw",new JSONObject().put("publicKey",Enrollment.b64(pub.getEncoded()))
            .put("payload",Enrollment.b64(withdrawal)).put("signature",Enrollment.b64(sign(withdrawal)))),true);
        if(!"withdrawn".equals(store.read().get(0).state)) throw new IllegalStateException();
        System.err.println("Withdrawal confirmed");
    }
}
