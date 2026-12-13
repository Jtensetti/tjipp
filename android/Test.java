package se.folkidentitet.tjipp;

class Test {
    public static void main(String[] args) {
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
