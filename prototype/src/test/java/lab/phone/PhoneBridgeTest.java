package lab.phone;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import lab.Metadata;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PhoneBridgeTest {
  private final ObjectNode result = new ObjectMapper().createObjectNode()
      .put("subject", "a".repeat(64)).put("credentialId", "b".repeat(64)).put("version", "c".repeat(64));
  private final ObjectNode identity = result.putObject("identity")
      .put("displayName", "ALICE SYNTHETIC").put("birthDateMrz", "900101");

  @Test void cardMarkerStaysInTheRegistryAndNeverAccompaniesAPortrait() {
    identity.put("documentType", "SWEDISH_NATIONAL_ID");
    var card = PhoneBridge.readIdentity(result);
    assertNull(card.portrait());
    assertEquals(Set.of(PhoneIdentity.SUBJECT, PhoneIdentity.CREDENTIAL, PhoneIdentity.VERSION,
        Metadata.DISPLAY_NAME, PhoneIdentity.BIRTH), card.attributes().keySet());
    identity.put("portraitJpeg", "/9j/2Q==");
    assertThrows(IllegalStateException.class, () -> PhoneBridge.readIdentity(result));
    identity.putNull("portraitJpeg");
    assertThrows(IllegalStateException.class, () -> PhoneBridge.readIdentity(result));
  }
  @Test void aMissingPortraitDoesNotImplyACard() {
    assertThrows(IllegalStateException.class, () -> PhoneBridge.readIdentity(result));
    identity.put("documentType", "OTHER");
    assertThrows(IllegalStateException.class, () -> PhoneBridge.readIdentity(result));
    identity.putNull("documentType");
    assertThrows(IllegalStateException.class, () -> PhoneBridge.readIdentity(result));
    identity.remove("documentType");
    identity.putNull("portraitJpeg");
    assertThrows(IllegalStateException.class, () -> PhoneBridge.readIdentity(result));
    identity.put("portraitJpeg", "");
    assertThrows(IllegalArgumentException.class, () -> PhoneBridge.readIdentity(result));
    identity.put("portraitJpeg", "/9j/2Q==");
    assertEquals("/9j/2Q==", PhoneBridge.readIdentity(result).portrait());
  }
}
