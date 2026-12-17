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
        ChipSession.Channel echo = data->new byte[]{(byte)0x90,0};
        String command=java.util.Base64.getEncoder().encodeToString(new byte[]{0,(byte)0xA4,0,0});
        ChipSession session = new ChipSession("demo");
        assert "kAA=".equals(session.step("demo",0,command,echo));
        try { session.step("demo",0,command,echo); throw new AssertionError(); }
        catch (java.io.IOException expected) {}
        try { session.step("demo",1,command,echo); throw new AssertionError(); }
        catch (java.io.IOException expected) {}
        for (byte[] bad : new byte[][]{{0,(byte)0xD6,0,0},{0,(byte)0xA4,0,0,3,1},{0,0},{(byte)0x80,(byte)0xA4,0,0}}) {
            try {
                new ChipSession("demo").step("demo",0,java.util.Base64.getEncoder().encodeToString(bad),
                    bytes->{ throw new AssertionError(); });
                throw new AssertionError();
            } catch (java.io.IOException expected) {}
        }
        try { new ChipSession("demo").step("other",0,command,echo); throw new AssertionError(); }
        catch (java.io.IOException expected) {}
        try { new ChipSession("demo").step("demo",0,command,b->new byte[4097]); throw new AssertionError(); }
        catch (java.io.IOException expected) {}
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
