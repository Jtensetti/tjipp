package se.folkidentitet.tjipp;

import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class WalletQRTest {
    private static int[] image(String payload, int startX) {
        int[] pixels = new int[900*720];
        Arrays.fill(pixels,0xffffffff);
        int[] code = WalletQR.render(payload,400);
        for (int row=0; row<400; row++) System.arraycopy(code,row*400,pixels,(row+160)*900+startX,400);
        return pixels;
    }

    @Test public void onlyCanonicalQrInsideCameraTargetIsAccepted() {
        String id="f".repeat(64);
        assertEquals(id,WalletQR.read(image("openid://request/"+id,250),900,720));
        assertNull(WalletQR.read(image("openid://request/"+id,0),900,720));
        for (String wrong : new String[]{"openid://request/"+id+"?foo", "https://request/"+id,
                "openid://request/"+id.toUpperCase(java.util.Locale.ROOT), "tjipp:meeting:v1:"+id})
            assertEquals("",WalletQR.read(image(wrong,250),900,720));
    }
}
