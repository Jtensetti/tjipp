package se.folkidentitet.tjipp;

import java.io.IOException;
import java.util.Base64;

// Wire format shared with PassportChipRelay.swift. The issuer validates the chip.
final class ChipSession {
    interface Channel { byte[] exchange(byte[] command) throws IOException; }
    private final String id;
    private int next;
    private boolean closed;

    ChipSession(String id) {
        if (id==null || id.isEmpty()) throw new IllegalArgumentException();
        this.id=id;
    }

    synchronized String step(String session, int sequence, String encoded, Channel channel) throws IOException {
        boolean ok=false;
        try {
            if (closed || !id.equals(session) || sequence!=next || next>=128 ||
                encoded==null || encoded.length()>348) throw new IOException("Session");
            byte[] data;
            try { data=Base64.getDecoder().decode(encoded); }
            catch (IllegalArgumentException malformed) { throw new IOException("Encoding"); }
            if (data.length<4 || data.length>261) throw new IOException("Length");
            switch (data[0]&255) {
                case 0: case 12: case 16: case 28: break;
                default: throw new IOException("Class");
            }
            switch (data[1]&255) {
                case 0xA4: case 0xB0: case 0x22: case 0x86: case 0xC0: break;
                default: throw new IOException("Instruction");
            }
            if (data.length>5) {
                int count=data[4]&255;
                if (count==0 || (data.length!=5+count && data.length!=6+count))
                    throw new IOException("Payload");
            }
            byte[] response=channel.exchange(data);
            if (response==null || response.length<2 || response.length>4096) throw new IOException("Response");
            next++;
            ok=true;
            return Base64.getEncoder().encodeToString(response);
        } finally {
            if (!ok) closed=true;
        }
    }

    synchronized void close() { closed=true; }
}
