package se.folkidentitet.tjipp;

import android.view.View;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={28,35})
public class RegistrationTest {
    @Test public void onlyAutomaticChecksShowTheVerifiedAttemptCount() throws Exception {
        var result=new org.json.JSONObject().put("attemptsRemaining",2);
        assertTrue(Registration.captureFailure(false,result).contains("2 försök kvar"));
        assertFalse(Registration.captureFailure(true,result).contains("försök kvar"));
        assertFalse(Registration.captureFailure(false,result.put("attemptsRemaining","5")).contains("försök kvar"));
        assertEquals(Main.refusal("ATTEMPT_LIMIT",0), Registration.captureFailure(false,result.put("attemptsRemaining",0)));
    }

    private static EditText code(View view) {
        if (view instanceof EditText edit) return edit;
        if (view instanceof ViewGroup group) {
            for (int i=0;i<group.getChildCount();i++) {
                EditText child=code(group.getChildAt(i));
                if (child!=null) return child;
            }
        }
        return null;
    }
    @Test public void secretsRequireConfiguredBuildAndNeverSurviveBackground() {
        try (var ctl=Robolectric.buildActivity(Main.class).setup()) {
            var window=ctl.get().getWindow();
            assertTrue((window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
            EditText input=code(window.getDecorView());
            if (!Api.configured() || Api.publicService()) assertNull(input);
            else {
                assertNotNull(input);
                assertFalse(input.isSaveEnabled());
                input.setText("sample");
            }
            ctl.pause().stop();
            ctl.restart().start().resume();
            if (Api.configured() && !Api.publicService()) assertEquals("",code(window.getDecorView()).getText().toString());
        }
    }
    @Test public void onlyPublicServiceDoesNotNeedPairing() {
        if (Api.publicService()) {
            assertTrue(Api.validPairing(""));
            assertFalse(Api.validPairing("x".repeat(43)));
            return;
        }
        try (var ctl=Robolectric.buildActivity(Registration.class).setup()) {
            assertTrue(ctl.get().isFinishing());
        }
    }
    @Test public void enforcesStreamingLimitWithoutContentLength() throws Exception {
        byte[] buf=new byte[Api.LIMIT];
        Arrays.fill(buf,(byte)' ');
        buf[0]='{'; buf[1]='}';
        assertEquals(0,Api.read(new ByteArrayInputStream(buf)).length());
        assertThrows(IOException.class,()->Api.read(new ByteArrayInputStream(Arrays.copyOf(buf,buf.length+1))));
    }
    @Test public void rejectsDuplicateNestedClaimsAndTrailingData() {
        for (String invalid:new String[]{"{\"credential\":{\"id\":1,\"id\":2}}","{}{}","[]","{bad:0}"})
            assertThrows(IOException.class,()->Api.read(new ByteArrayInputStream(
                invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }
}
