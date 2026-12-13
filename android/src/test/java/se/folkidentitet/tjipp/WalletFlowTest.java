package se.folkidentitet.tjipp;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={28,31,35,36})
public class WalletFlowTest {
    private static TextView find(View v, String prefix) {
        if (v instanceof TextView && ((TextView)v).getText().toString().startsWith(prefix))
            return (TextView)v;
        if (v instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)v;
            for (int i=0;i<group.getChildCount();i++) {
                TextView match=find(group.getChildAt(i),prefix);
                if (match!=null) return match;
            }
        }
        return null;
    }

    private static void tap(View root,String prefix) {
        TextView view=find(root,prefix);
        assertNotNull(prefix,view);
        assertTrue(prefix,view.performClick());
    }

    @Test public void demoRequestsAndBackgroundLock() {
        try (ActivityController<Wallet> controller=Robolectric.buildActivity(Wallet.class).setup()) {
            View root=controller.get().getWindow().getDecorView();
            assertNull(find(root,"ALEX LIND"));
            tap(root,"Öppna Tjipp");
            tap(root,"Legitimera mig");
            assertNotNull(find(root,"Exempelkommun"));
            tap(root,"Avvisa");
            assertNotNull(find(root,"Exempelkommun · Avvisad"));
            tap(root,"Inställningar");
            assertNotNull(find(root,"Kontrollera telefonen"));
            assertNotNull(find(root,"Testa NFC"));
            controller.pause().stop().restart().start().resume();
            assertNotNull(find(root,"Öppna Tjipp"));
            assertNull(find(root,"ALEX LIND"));
        }
    }
}
