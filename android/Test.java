package se.folkidentitet.tjipp;

class Test {
    public static void main(String[] args) throws Exception {
        java.security.KeyPairGenerator keys=java.security.KeyPairGenerator.getInstance("EC");
        keys.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
        java.security.KeyPair pair=keys.generateKeyPair();
        java.security.Signature signer=java.security.Signature.getInstance("SHA256withECDSA");
        signer.initSign(pair.getPrivate());
        DeviceProof proof=new DeviceProof();
        proof.prepare(signer);
        byte[] sig=signer.sign();
        assert !new DeviceProof().finish(pair.getPublic(),sig);
        assert proof.finish(pair.getPublic(),sig);
        assert !proof.finish(pair.getPublic(),sig);
        DeviceProof cancelled=new DeviceProof();
        cancelled.close();
        assert !cancelled.finish(pair.getPublic(),sig);
        DeviceProof wrong=new DeviceProof();
        wrong.prepare(signer);
        assert !wrong.finish(keys.generateKeyPair().getPublic(),signer.sign());
        Demo d = new Demo();
        Demo.Request login = d.pending;
        assert !d.decide(login,true,"");
        d.locked=false;
        assert d.decide(login,true,"");
        assert !d.decide(login,true,"");
        assert !d.decide(d.pending,true,"999999");
        assert d.decide(d.pending,true,"628419");
        assert d.history.size()==2;
        d = new Demo(); d.locked=false;
        assert d.decide(login,false,"");
        assert d.history.get(0).contains("Avvisad");
        d = new Demo();
        d.locked=false;
        d.revoke();
        assert !d.decide(login,true,"");
        String sample="L898902C36UTO7408122F1204159ZE184226B<<<<<10";
        assert sample.equals(PassportMRZ.parse(sample));
        assert PassportMRZ.parse(sample.replace("812","813"))==null;
        assert PassportMRZ.parse(sample.substring(1))==null;
    }
}
