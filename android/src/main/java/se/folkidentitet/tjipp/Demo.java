package se.folkidentitet.tjipp;

import java.util.ArrayList;
import java.util.List;

final class Demo {
    boolean locked = true, revoked;
    final List<String> history = new ArrayList<>();
    enum Request {
        LOGIN("Exempelkommun", "Logga in på Mina sidor", "482 731"),
        SIGN("Exempelbostäder", "Skriv under hyresavtal", "719 204");
        final String party, purpose, code;
        Request(String p, String action, String c) { party=p; purpose=action; code=c; }
    }
    Request pending = Request.LOGIN;
    void revoke() {
        if (locked || revoked) return;
        revoked = true;
        pending = null;
        history.add(0, "Demo-ID spärrat");
    }
    boolean decide(Request request, boolean yes, String pin) {
        if (locked || revoked || request == null || request != pending) return false;
        if (yes && request == Request.SIGN && !"628419".equals(pin)) return false;
        history.add(0, request.party+" · "+ (yes ? "Godkänd" : "Avvisad"));
        pending = request == Request.LOGIN ? Request.SIGN : null;
        return true;
    }
}
